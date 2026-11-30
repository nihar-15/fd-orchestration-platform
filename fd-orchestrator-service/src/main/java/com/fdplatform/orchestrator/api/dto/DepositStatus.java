package com.fdplatform.orchestrator.api.dto;

/** The three answers a customer can ever receive about a deposit. */
public enum DepositStatus {

    /** The fixed deposit exists at the bank. */
    SUCCESS,

    /** The bank processed the request and rejected it for a business reason. */
    FAILED,

    /**
     * The bank did not confirm in time and the outcome is genuinely unknown.
     *
     * <p>This is never a final answer: repeating the identical request with the
     * same {@code Idempotency-Key} resolves it, because the service will find
     * whatever the bank actually recorded instead of creating a second deposit.
     */
    PENDING
}
