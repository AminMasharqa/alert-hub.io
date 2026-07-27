package com.alerthub.common.error;

import com.alerthub.common.error.ApiErrorResponse.ErrorDetail;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.time.Instant;
import java.util.List;

/**
 * Central exception → ApiErrorResponse translation.
 * Per ARCHITECTURE.md §5.3.
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @Value("${spring.application.name:unknown-service}")
    private String serviceName;

    @ExceptionHandler(AlertHubException.class)
    public ResponseEntity<ApiErrorResponse> handleDomain(AlertHubException ex,
                                                         HttpServletRequest request) {
        HttpStatus status = ex.status();
        if (status.is5xxServerError()) {
            log.error("Domain failure code={} path={}", ex.errorCode(), request.getRequestURI(), ex);
        } else {
            log.warn("Domain rejection code={} path={} msg={}",
                    ex.errorCode(), request.getRequestURI(), ex.getMessage());
        }
        return ResponseEntity.status(status).body(build(status, ex.errorCode(),
                ex.getMessage(), request, ex.details()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiErrorResponse> handleValidation(MethodArgumentNotValidException ex,
                                                             HttpServletRequest request) {
        List<ErrorDetail> details = ex.getBindingResult().getFieldErrors().stream()
                .map(fieldError -> new ErrorDetail(
                        fieldError.getField(),
                        fieldError.getDefaultMessage(),
                        String.valueOf(fieldError.getRejectedValue())))
                .toList();
        return ResponseEntity.badRequest().body(build(HttpStatus.BAD_REQUEST,
                serviceCode() + "-400-000", "Request validation failed", request, details));
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ApiErrorResponse> handleAccessDenied(AccessDeniedException ex,
                                                               HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(build(HttpStatus.FORBIDDEN,
                "SEC-403-001", "Insufficient permission for this operation", request, List.of()));
    }

    /** Catch-all: never leak a stack trace or an internal message to the client. */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiErrorResponse> handleUnexpected(Exception ex,
                                                             HttpServletRequest request) {
        log.error("Unhandled exception path={}", request.getRequestURI(), ex);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(build(HttpStatus.INTERNAL_SERVER_ERROR, serviceCode() + "-500-000",
                        "An unexpected error occurred. Reference the traceId when reporting.",
                        request, List.of()));
    }

    private ApiErrorResponse build(HttpStatus status, String code, String message,
                                   HttpServletRequest request, List<ErrorDetail> details) {
        return new ApiErrorResponse(
                Instant.now(), status.value(), status.getReasonPhrase(), code, message,
                request.getRequestURI(), request.getMethod(), serviceName,
                MDC.get("traceId"), details);
    }

    private String serviceCode() {
        return switch (serviceName) {
            case "loader-service"       -> "LDR";
            case "security-service"     -> "SEC";
            case "action-service"       -> "ACT";
            case "metric-service"       -> "MTR";
            case "processor-service"    -> "PRC";
            case "sender-email-service" -> "EML";
            case "sender-sms-service"   -> "SMS";
            case "user-service"         -> "USR";
            case "evaluation-service"   -> "EVL";
            case "logger-service"       -> "LOG";
            default                     -> "GEN";
        };
    }
}
