package com.fdplatform.orchestrator.bank;

/**
 * The two calls the Deposit Service makes against the bank.
 *
 * <p>The distinction matters for safety, not just for logging: a status read is
 * a safe GET that may be repeated freely, whereas a create is an unsafe POST
 * that must never be replayed automatically.
 */
public enum BankOperation {

    /** {@code GET /fake-bank/transactions/{ref}} - safe, repeatable. */
    STATUS_READ(true),

    /** {@code POST /fake-bank/fd} - unsafe, never automatically retried. */
    CREATE_FD(false);

    private final boolean safeToRepeat;

    BankOperation(boolean safeToRepeat) {
        this.safeToRepeat = safeToRepeat;
    }

    public boolean isSafeToRepeat() {
        return safeToRepeat;
    }
}
