package com.fdplatform.orchestrator.bank.exception;

import com.fdplatform.orchestrator.bank.BankOperation;

/**
 * The bank rejected the create with HTTP 409 because the transaction reference
 * has already been used.
 *
 * <p>This is a <em>good</em> outcome, not a technical failure: it is the bank's
 * duplicate guard doing exactly its job, and it proves no second fixed deposit
 * was created. It is therefore deliberately not a {@link BankTechnicalException}
 * and never counts towards the circuit breaker. The caller resolves the real
 * result with a follow-up status read.
 */
public class BankDuplicateTransactionException extends BankIntegrationException {

    private final transient String transactionRef;

    public BankDuplicateTransactionException(String transactionRef) {
        super(BankOperation.CREATE_FD, "transaction reference already processed by the bank", null);
        this.transactionRef = transactionRef;
    }

    public String getTransactionRef() {
        return transactionRef;
    }
}
