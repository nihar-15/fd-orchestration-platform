package com.fdplatform.orchestrator.bank.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** Internal wire model for the bank's error payload, e.g. {@code {"code":"NOT_FOUND"}}. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record BankFdErrorResponse(String code) {

    public static final String DUPLICATE_TRANSACTION = "DUPLICATE_TRANSACTION";
    public static final String BANK_UNAVAILABLE = "BANK_UNAVAILABLE";
    public static final String NOT_FOUND = "NOT_FOUND";
}
