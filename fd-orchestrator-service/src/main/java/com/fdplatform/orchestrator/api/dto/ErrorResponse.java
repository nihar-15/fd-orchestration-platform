package com.fdplatform.orchestrator.api.dto;

import java.time.Instant;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * The single error shape every failing endpoint returns.
 *
 * <p>Messages are written by this service, never copied from an exception or
 * from the bank, so no internal detail can leak to a caller.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@Schema(description = "Uniform error payload")
public record ErrorResponse(

        @Schema(example = "VALIDATION_ERROR", description = "Stable machine readable code")
        String code,

        @Schema(example = "Request validation failed.")
        String message,

        @Schema(example = "FD3f2a8c91b04e7d6a52", description = "Present when the reference is already known")
        String transactionRef,

        @Schema(description = "Field level problems, present for validation errors")
        List<FieldViolation> details,

        Instant timestamp) {

    public static ErrorResponse of(String code, String message) {
        return new ErrorResponse(code, message, null, null, Instant.now());
    }

    public static ErrorResponse of(String code, String message, String transactionRef) {
        return new ErrorResponse(code, message, transactionRef, null, Instant.now());
    }

    public static ErrorResponse validation(String message, List<FieldViolation> details) {
        return new ErrorResponse("VALIDATION_ERROR", message, null, details, Instant.now());
    }

    /** One rejected field. */
    @Schema(description = "A single field level validation problem")
    public record FieldViolation(
            @Schema(example = "tenureMonths") String field,
            @Schema(example = "tenureMonths must be between 6 and 120") String message) {
    }
}
