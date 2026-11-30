package com.fdplatform.orchestrator.bank.exception;

import com.fdplatform.orchestrator.bank.BankOperation;

/**
 * The bank failed to give us a usable answer. These - and only these - are the
 * failures the circuit breaker counts, because they indicate the dependency is
 * sick rather than the request being wrong.
 *
 * <p>Two orthogonal flags drive every downstream decision:
 *
 * <ul>
 *   <li>{@link #isTransportLevel()} - the failure happened at the socket layer
 *       rather than being a deliberate HTTP answer. A <em>status read</em> may
 *       be repeated once when this is true.</li>
 *   <li>{@link #isOutcomeUncertain()} - we cannot tell whether the bank applied
 *       the request. When this is true for a create, the deposit must be
 *       reported as {@code PENDING}; it must never be retried and must never be
 *       reported as failed.</li>
 * </ul>
 */
public abstract class BankTechnicalException extends BankIntegrationException {

    private final boolean transportLevel;
    private final boolean outcomeUncertain;

    protected BankTechnicalException(BankOperation operation,
                                     String message,
                                     Throwable cause,
                                     boolean transportLevel,
                                     boolean outcomeUncertain) {
        super(operation, message, cause);
        this.transportLevel = transportLevel;
        this.outcomeUncertain = outcomeUncertain;
    }

    /** @return {@code true} for socket/connection level failures. */
    public boolean isTransportLevel() {
        return transportLevel;
    }

    /** @return {@code true} when the bank may or may not have applied the request. */
    public boolean isOutcomeUncertain() {
        return outcomeUncertain;
    }

    /**
     * A status read may be repeated once when the failure was at the transport
     * layer. A create is never repeatable, whatever the failure was.
     */
    public boolean isRepeatable() {
        return transportLevel && getOperation() != null && getOperation().isSafeToRepeat();
    }
}
