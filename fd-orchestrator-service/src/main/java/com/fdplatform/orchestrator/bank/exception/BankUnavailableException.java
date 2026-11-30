package com.fdplatform.orchestrator.bank.exception;

import com.fdplatform.orchestrator.bank.BankOperation;

/**
 * The bank is down and the request was provably <em>not</em> applied.
 *
 * <p>Two situations qualify:
 *
 * <ul>
 *   <li>the bank answered HTTP 503 (it decided not to process the request);</li>
 *   <li>we never managed to open a connection (refused, DNS failure, connect
 *       timeout) so no bytes reached the bank.</li>
 * </ul>
 *
 * <p>Because the outcome is <em>certain</em>, the customer can safely be told the
 * deposit did not happen, and a later retry with the same Idempotency-Key will
 * create it for the first time.
 */
public class BankUnavailableException extends BankTechnicalException {

    public BankUnavailableException(BankOperation operation, String message, Throwable cause,
                                    boolean transportLevel) {
        super(operation, message, cause, transportLevel, false);
    }

    /** HTTP 503 answered by the bank itself. */
    public static BankUnavailableException serviceUnavailable(BankOperation operation) {
        return new BankUnavailableException(operation, "bank responded 503", null, false);
    }

    /** No connection could be established, so nothing was sent. */
    public static BankUnavailableException notReachable(BankOperation operation, Throwable cause) {
        return new BankUnavailableException(operation, "bank not reachable", cause, true);
    }
}
