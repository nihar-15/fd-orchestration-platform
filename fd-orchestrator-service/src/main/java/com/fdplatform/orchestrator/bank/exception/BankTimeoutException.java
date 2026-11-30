package com.fdplatform.orchestrator.bank.exception;

import com.fdplatform.orchestrator.bank.BankOperation;

/**
 * The request was sent but no response arrived inside the read timeout.
 *
 * <p>This is the dangerous case: the bank may well have created the fixed
 * deposit and simply been slow to answer. The outcome is therefore
 * <em>uncertain</em>, which is why a create that ends here becomes
 * {@code PENDING} and is never replayed.
 */
public class BankTimeoutException extends BankTechnicalException {

    public BankTimeoutException(BankOperation operation, String message, Throwable cause) {
        super(operation, message, cause, true, true);
    }

    public static BankTimeoutException readTimeout(BankOperation operation, Throwable cause) {
        return new BankTimeoutException(operation, "bank did not respond within the read timeout", cause);
    }

    /** An I/O error after the request was already on the wire. */
    public static BankTimeoutException inFlightIoFailure(BankOperation operation, Throwable cause) {
        return new BankTimeoutException(operation, "bank connection failed while the request was in flight", cause);
    }
}
