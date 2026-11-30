package com.fdplatform.orchestrator.api.dto;

import java.math.BigDecimal;

import com.fasterxml.jackson.annotation.JsonInclude;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Customer-facing representation of a deposit.
 *
 * <p>Account numbers only ever appear masked. The raw {@code sourceAccount} the
 * customer sent and the {@code fdAccountNumber} the bank generated are both
 * reduced to their last four digits before they reach this record.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@Schema(description = "Fixed deposit booking result")
public record DepositResponse(

        @Schema(example = "FD3f2a8c91b04e7d6a52")
        String transactionRef,

        @Schema(example = "SUCCESS")
        DepositStatus status,

        @Schema(example = "****7890", description = "Funding account, last 4 digits only")
        String maskedSourceAccount,

        @Schema(example = "****1235", description = "Created FD account, last 4 digits only")
        String maskedFdAccountNumber,

        @Schema(example = "25000")
        BigDecimal amount,

        @Schema(example = "12")
        Integer tenureMonths,

        @Schema(example = "INSUFFICIENT_FUNDS", description = "Present only when status is FAILED")
        String failureReason,

        @Schema(example = "Fixed deposit created successfully.")
        String message) {
}
