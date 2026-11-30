package com.fdplatform.orchestrator.bank.exception;

import com.fdplatform.orchestrator.bank.BankOperation;

/** Root of every failure the bank integration can surface. */
public abstract class BankIntegrationException extends RuntimeException {

    private final transient BankOperation operation;

    protected BankIntegrationException(BankOperation operation, String message, Throwable cause) {
        super(message, cause);
        this.operation = operation;
    }

    public BankOperation getOperation() {
        return operation;
    }
}
