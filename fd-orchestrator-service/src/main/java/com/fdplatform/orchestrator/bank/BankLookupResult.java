package com.fdplatform.orchestrator.bank;

import com.fdplatform.orchestrator.bank.dto.BankFdTransactionResponse;

/**
 * Outcome of a status read.
 *
 * <p>"Not found" is modelled as a value rather than an exception on purpose: for
 * this service a missing transaction is the completely normal first step of a
 * brand new deposit, not an error condition.
 */
public record BankLookupResult(boolean found, BankFdTransactionResponse transaction) {

    private static final BankLookupResult NOT_FOUND = new BankLookupResult(false, null);

    /** The bank has no record of this reference; it is safe to create. */
    public static BankLookupResult notFound() {
        return NOT_FOUND;
    }

    /** The bank already holds a terminal result for this reference. */
    public static BankLookupResult found(BankFdTransactionResponse transaction) {
        return new BankLookupResult(true, transaction);
    }
}
