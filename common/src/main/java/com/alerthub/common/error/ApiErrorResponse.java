package com.alerthub.common.error;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.util.List;

/**
 * Uniform error envelope returned by every Alert Hub service.
 * Per ARCHITECTURE.md §5.3.
 */
@Schema(name = "ApiErrorResponse", description = "Uniform error envelope for every Alert Hub service")
public record ApiErrorResponse(

        @Schema(example = "2026-07-27T09:41:12.338Z") Instant timestamp,
        @Schema(example = "409")                      int status,
        @Schema(example = "Conflict")                 String error,
        @Schema(example = "MTR-409-002",
                description = "Stable machine-readable code: {SERVICE}-{HTTP}-{SEQ}")
        String errorCode,
        @Schema(example = "Metric 2 cannot be deleted while referenced by active actions")
        String message,
        @Schema(example = "/api/v1/metrics/2")        String path,
        @Schema(example = "DELETE")                   String method,
        @Schema(example = "metric-service")           String service,
        @Schema(example = "4bf92f3577b34da6a3ce929d0e0e4736") String traceId,
        List<ErrorDetail> details) {

    @Schema(name = "ErrorDetail")
    public record ErrorDetail(String field, String issue, String value) { }
}
