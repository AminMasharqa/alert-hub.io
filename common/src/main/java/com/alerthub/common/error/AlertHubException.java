package com.alerthub.common.error;

import com.alerthub.common.error.ApiErrorResponse.ErrorDetail;
import org.springframework.http.HttpStatus;

import java.util.List;

/**
 * Base class for every Alert Hub domain exception.
 * Per ARCHITECTURE.md §5.3.
 */
public abstract class AlertHubException extends RuntimeException {

    private final HttpStatus status;
    private final String errorCode;
    private final List<ErrorDetail> details;

    protected AlertHubException(HttpStatus status, String errorCode, String message) {
        this(status, errorCode, message, List.of(), null);
    }

    protected AlertHubException(HttpStatus status, String errorCode, String message,
                                List<ErrorDetail> details, Throwable cause) {
        super(message, cause);
        this.status = status;
        this.errorCode = errorCode;
        this.details = details == null ? List.of() : List.copyOf(details);
    }

    public HttpStatus status()         { return status; }
    public String errorCode()          { return errorCode; }
    public List<ErrorDetail> details() { return details; }
}
