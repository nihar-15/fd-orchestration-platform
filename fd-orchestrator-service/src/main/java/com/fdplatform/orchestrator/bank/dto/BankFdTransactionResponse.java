package com.fdplatform.orchestrator.bank.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * Internal wire model returned by both bank endpoints.
 *
 * <p>Unknown properties are ignored so that a future bank release adding fields
 * does not turn every call into a protocol error.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record BankFdTransactionResponse(
        String transactionRef,
        String status,
        String fdAccountNumber,
        String reason) {
}
