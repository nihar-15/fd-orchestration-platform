package com.fdplatform.orchestrator.api.dto;

import java.math.BigDecimal;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

/**
 * Customer-facing request body for {@code POST /v1/deposits}.
 *
 * <p>Note what is <em>absent</em>: there is no {@code transactionRef}. The
 * reference is derived by the service from the mandatory headers, so a customer
 * cannot accidentally - or deliberately - collide with someone else's deposit.
 */
@Schema(description = "Fixed deposit booking request")
public record DepositRequest(

        @Schema(example = "CUST-1001", description = "Caller's own customer identifier")
        @NotBlank(message = "customerRef is required")
        @Pattern(regexp = "^[A-Za-z0-9._-]{3,64}$",
                message = "customerRef must be 3-64 characters of letters, digits, dot, underscore or hyphen")
        String customerRef,

        @Schema(example = "501234567890", description = "Funding account number; only the last 4 digits are ever echoed back")
        @NotBlank(message = "sourceAccount is required")
        @Pattern(regexp = "^[0-9]{9,18}$", message = "sourceAccount must be 9-18 digits")
        String sourceAccount,

        @Schema(example = "25000", description = "Deposit amount in INR")
        @NotNull(message = "amount is required")
        @DecimalMin(value = "1", message = "amount must be at least 1")
        @DecimalMax(value = "10000000", message = "amount must not exceed 10000000")
        @Digits(integer = 8, fraction = 2, message = "amount must have at most 8 integer and 2 fraction digits")
        BigDecimal amount,

        @Schema(example = "12", description = "Deposit tenure in months")
        @NotNull(message = "tenureMonths is required")
        @Min(value = 6, message = "tenureMonths must be between 6 and 120")
        @Max(value = 120, message = "tenureMonths must be between 6 and 120")
        Integer tenureMonths) {
}
