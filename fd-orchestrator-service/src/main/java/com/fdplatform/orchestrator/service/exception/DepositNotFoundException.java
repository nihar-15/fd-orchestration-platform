package com.fdplatform.orchestrator.service.exception;

/** The bank has no record of the requested transaction reference. */
public class DepositNotFoundException extends RuntimeException {

    private final transient String transactionRef;

    public DepositNotFoundException(String transactionRef) {
        super("no deposit recorded for the supplied transaction reference");
        this.transactionRef = transactionRef;
    }

    public String getTransactionRef() {
        return transactionRef;
    }
}
