package com.fdplatform.orchestrator.service.exception;

/**
 * Raised inside the circuit-breaker-guarded section when a create finished with
 * an unknown outcome.
 *
 * <p>It is an exception rather than a return value for one specific reason: the
 * circuit breaker must <em>count</em> it. A bank that keeps timing out is a sick
 * bank, even though each individual customer gets a polite {@code 202 PENDING}.
 * The service catches it immediately outside the guarded call and converts it
 * into that pending response, so it never reaches the HTTP layer as an error.
 */
public class DepositPendingException extends RuntimeException {

    private final transient String transactionRef;

    public DepositPendingException(String transactionRef, String message, Throwable cause) {
        super(message, cause);
        this.transactionRef = transactionRef;
    }

    public String getTransactionRef() {
        return transactionRef;
    }
}
