package com.fdplatform.orchestrator.bank.exception;

import com.fdplatform.orchestrator.bank.BankOperation;

/**
 * The bank answered, but not in a way the agreed contract allows: malformed
 * JSON, a missing status, an unexpected HTTP code.
 *
 * <p>The HTTP exchange completed, so the bank may well have applied the change -
 * we simply cannot read the verdict. The outcome is treated as uncertain for the
 * same reason a timeout is.
 */
public class BankProtocolException extends BankTechnicalException {

    public BankProtocolException(BankOperation operation, String message, Throwable cause) {
        super(operation, message, cause, false, true);
    }

    public static BankProtocolException unexpectedStatus(BankOperation operation, int httpStatus) {
        return new BankProtocolException(operation, "unexpected HTTP status " + httpStatus, null);
    }

    public static BankProtocolException unreadableBody(BankOperation operation, Throwable cause) {
        return new BankProtocolException(operation, "bank response body could not be read", cause);
    }

    public static BankProtocolException contractViolation(BankOperation operation, String detail) {
        return new BankProtocolException(operation, "bank response violated the contract: " + detail, null);
    }
}
