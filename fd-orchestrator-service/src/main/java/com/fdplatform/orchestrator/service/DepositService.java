package com.fdplatform.orchestrator.service;

import java.util.function.Supplier;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.fdplatform.orchestrator.api.dto.DepositRequest;
import com.fdplatform.orchestrator.api.dto.DepositResponse;
import com.fdplatform.orchestrator.api.dto.DepositStatus;
import com.fdplatform.orchestrator.bank.BankConnector;
import com.fdplatform.orchestrator.bank.BankLookupResult;
import com.fdplatform.orchestrator.bank.dto.BankFdCreateRequest;
import com.fdplatform.orchestrator.bank.dto.BankFdTransactionResponse;
import com.fdplatform.orchestrator.bank.dto.BankTransactionStatus;
import com.fdplatform.orchestrator.bank.exception.BankDuplicateTransactionException;
import com.fdplatform.orchestrator.bank.exception.BankProtocolException;
import com.fdplatform.orchestrator.bank.exception.BankTechnicalException;
import com.fdplatform.orchestrator.service.exception.DepositNotFoundException;
import com.fdplatform.orchestrator.service.exception.DepositPendingException;
import com.fdplatform.orchestrator.support.AccountMasker;

/**
 * Orchestrates a deposit against the bank. Holds no state whatsoever.
 *
 * <h2>Status first, create second</h2>
 *
 * Every attempt begins with a status read on the deterministic transaction
 * reference. That single step is what makes the endpoint idempotent without a
 * database:
 *
 * <pre>
 *   ref = f(clientId, idempotencyKey)          deterministic, no storage needed
 *
 *   GET  /fake-bank/transactions/{ref}
 *        +-- 200 -> the bank already has a verdict -> replay it, create nothing
 *        +-- 404 -> nothing exists yet            -> proceed to create
 *
 *   POST /fake-bank/fd                          issued at most once, never retried
 *        +-- 200 SUCCESS / FAILED -> final answer
 *        +-- 409 DUPLICATE        -> a concurrent twin won the race; read the
 *        |                           authoritative result back
 *        +-- 503 / not reachable  -> provably not created -> BANK_UNAVAILABLE
 *        +-- timeout / garbage    -> outcome unknown -> PENDING, and never retry
 * </pre>
 *
 * <h2>Why a timeout becomes PENDING and not FAILED</h2>
 *
 * When the bank accepts a create and then fails to answer in time, the deposit
 * may well exist. Reporting {@code FAILED} would invite the customer to book a
 * second one; retrying automatically would do the same thing without even
 * asking. {@code PENDING} is the only honest answer, and the next retry with the
 * same {@code Idempotency-Key} converges on whatever the bank actually recorded.
 */
@Service
public class DepositService {

    private static final Logger log = LoggerFactory.getLogger(DepositService.class);

    private static final String MSG_CREATED = "Fixed deposit created successfully.";
    private static final String MSG_REPLAYED =
            "Fixed deposit already exists for this Idempotency-Key; returning the recorded result.";
    private static final String MSG_REJECTED = "The bank rejected this deposit.";
    private static final String MSG_PENDING =
            "The bank has not confirmed this deposit yet. Retry the identical request with the same "
                    + "Idempotency-Key to obtain the final result; no duplicate deposit will be created.";

    private final BankConnector bankConnector;
    private final TransactionReferenceGenerator referenceGenerator;
    private final CircuitBreaker bankCircuitBreaker;

    public DepositService(BankConnector bankConnector,
                          TransactionReferenceGenerator referenceGenerator,
                          CircuitBreaker bankCircuitBreaker) {
        this.bankConnector = bankConnector;
        this.referenceGenerator = referenceGenerator;
        this.bankCircuitBreaker = bankCircuitBreaker;
    }

    // ------------------------------------------------------------------
    // POST /v1/deposits
    // ------------------------------------------------------------------

    public DepositOutcome createDeposit(DepositCommand command) {

        String transactionRef =
                referenceGenerator.generate(command.clientId(), command.idempotencyKey());

        DepositRequest request = command.request();

        log.info("deposit.create.start ref={} clientId={} maskedSourceAccount={} amount={} tenureMonths={}",
                transactionRef, command.clientId(),
                AccountMasker.mask(request.sourceAccount()), request.amount(), request.tenureMonths());

        try {
            return guarded(() -> orchestrateCreate(transactionRef, command));

        } catch (DepositPendingException ex) {
            // Already counted by the circuit breaker inside guarded(); the
            // customer gets an honest "not confirmed yet" instead of an error.
            log.warn("deposit.create.pending ref={} clientId={} cause={}",
                    transactionRef, command.clientId(), causeName(ex));
            return DepositOutcome.created(pendingResponse(transactionRef, request));
        }
    }

    private DepositOutcome orchestrateCreate(String transactionRef, DepositCommand command) {

        // --- 1. Status first -------------------------------------------------
        BankLookupResult existing = bankConnector.fetchTransaction(transactionRef);

        if (existing.found()) {
            log.info("deposit.create.replay ref={} clientId={} bankStatus={}",
                    transactionRef, command.clientId(), existing.transaction().status());
            return DepositOutcome.replayed(
                    toResponse(transactionRef, existing.transaction(), command.request(), MSG_REPLAYED));
        }

        // --- 2. Create second, exactly once ----------------------------------
        DepositRequest request = command.request();
        BankFdCreateRequest bankRequest = new BankFdCreateRequest(
                transactionRef,
                request.customerRef(),
                request.sourceAccount(),
                request.amount(),
                request.tenureMonths());

        try {
            BankFdTransactionResponse created = bankConnector.createFixedDeposit(bankRequest);

            log.info("deposit.create.completed ref={} clientId={} bankStatus={}",
                    transactionRef, command.clientId(), created.status());

            return DepositOutcome.created(
                    toResponse(transactionRef, created, request,
                            isSuccess(created) ? MSG_CREATED : MSG_REJECTED));

        } catch (BankDuplicateTransactionException ex) {
            // A concurrent request carrying the same Idempotency-Key slipped in
            // between our status read and our create. The bank refused to make a
            // second deposit, which is exactly right - now find out what the
            // winner recorded.
            return resolveAfterDuplicate(transactionRef, command);

        } catch (BankTechnicalException ex) {
            if (ex.isOutcomeUncertain()) {
                // Deliberately NOT retried. See the class javadoc.
                throw new DepositPendingException(transactionRef,
                        "bank outcome unknown after create", ex);
            }
            // Provably not created: let it surface as BANK_UNAVAILABLE.
            throw ex;
        }
    }

    private DepositOutcome resolveAfterDuplicate(String transactionRef, DepositCommand command) {

        log.info("deposit.create.duplicateRace ref={} clientId={}", transactionRef, command.clientId());

        try {
            BankLookupResult winner = bankConnector.fetchTransaction(transactionRef);

            if (winner.found()) {
                return DepositOutcome.replayed(
                        toResponse(transactionRef, winner.transaction(), command.request(), MSG_REPLAYED));
            }

            // The bank says "already processed" but cannot show the record.
            // Nothing safe is left to do except report it as unresolved.
            throw new DepositPendingException(transactionRef,
                    "bank reported a duplicate but has no retrievable record", null);

        } catch (BankTechnicalException ex) {
            throw new DepositPendingException(transactionRef,
                    "could not resolve the duplicate outcome", ex);
        }
    }

    // ------------------------------------------------------------------
    // GET /v1/deposits/{transactionRef}
    // ------------------------------------------------------------------

    public DepositResponse getDeposit(String transactionRef) {

        log.info("deposit.status.start ref={}", transactionRef);

        BankLookupResult lookup = guarded(() -> bankConnector.fetchTransaction(transactionRef));

        if (!lookup.found()) {
            log.info("deposit.status.notFound ref={}", transactionRef);
            throw new DepositNotFoundException(transactionRef);
        }

        BankFdTransactionResponse transaction = lookup.transaction();
        log.info("deposit.status.found ref={} bankStatus={}", transactionRef, transaction.status());

        return toResponse(transactionRef, transaction, null,
                isSuccess(transaction) ? MSG_CREATED : MSG_REJECTED);
    }

    // ------------------------------------------------------------------
    // Circuit breaker
    // ------------------------------------------------------------------

    /**
     * Runs one customer request through the circuit breaker.
     *
     * <p>The breaker wraps the <em>whole</em> orchestration rather than each
     * individual HTTP call, so one customer request contributes exactly one
     * sample. "Five consecutive technical failures" therefore means five
     * consecutive broken deposit attempts, which is what an operator expects -
     * rather than being diluted by the successful 404 status read that precedes
     * every failing create.
     *
     * <p>Business outcomes (a {@code FAILED} deposit, an unknown reference) are
     * configured as ignored exceptions and never move the breaker.
     */
    private <T> T guarded(Supplier<T> action) {
        return CircuitBreaker.decorateSupplier(bankCircuitBreaker, action).get();
    }

    // ------------------------------------------------------------------
    // Mapping
    // ------------------------------------------------------------------

    private DepositResponse toResponse(String transactionRef,
                                       BankFdTransactionResponse transaction,
                                       DepositRequest request,
                                       String message) {

        BankTransactionStatus bankStatus = BankTransactionStatus.fromWire(transaction.status());

        if (bankStatus == null) {
            throw BankProtocolException.contractViolation(
                    com.fdplatform.orchestrator.bank.BankOperation.STATUS_READ,
                    "unrecognised transaction status");
        }

        boolean success = bankStatus == BankTransactionStatus.SUCCESS;

        return new DepositResponse(
                transactionRef,
                success ? DepositStatus.SUCCESS : DepositStatus.FAILED,
                request == null ? null : AccountMasker.mask(request.sourceAccount()),
                AccountMasker.mask(transaction.fdAccountNumber()),
                request == null ? null : request.amount(),
                request == null ? null : request.tenureMonths(),
                success ? null : transaction.reason(),
                message);
    }

    private DepositResponse pendingResponse(String transactionRef, DepositRequest request) {
        return new DepositResponse(
                transactionRef,
                DepositStatus.PENDING,
                AccountMasker.mask(request.sourceAccount()),
                null,
                request.amount(),
                request.tenureMonths(),
                null,
                MSG_PENDING);
    }

    private boolean isSuccess(BankFdTransactionResponse transaction) {
        return BankTransactionStatus.fromWire(transaction.status()) == BankTransactionStatus.SUCCESS;
    }

    /** Exception type only - messages and stack traces stay out of operational logs. */
    private String causeName(Throwable throwable) {
        Throwable cause = throwable.getCause();
        return cause == null ? throwable.getClass().getSimpleName() : cause.getClass().getSimpleName();
    }
}
