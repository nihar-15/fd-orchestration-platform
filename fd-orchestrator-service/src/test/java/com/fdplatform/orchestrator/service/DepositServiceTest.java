package com.fdplatform.orchestrator.service;

import java.time.Duration;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.fdplatform.orchestrator.api.dto.DepositResponse;
import com.fdplatform.orchestrator.api.dto.DepositStatus;
import com.fdplatform.orchestrator.bank.BankConnector;
import com.fdplatform.orchestrator.bank.BankLookupResult;
import com.fdplatform.orchestrator.bank.BankOperation;
import com.fdplatform.orchestrator.bank.dto.BankFdCreateRequest;
import com.fdplatform.orchestrator.bank.dto.BankFdTransactionResponse;
import com.fdplatform.orchestrator.bank.exception.BankDuplicateTransactionException;
import com.fdplatform.orchestrator.bank.exception.BankProtocolException;
import com.fdplatform.orchestrator.bank.exception.BankTimeoutException;
import com.fdplatform.orchestrator.bank.exception.BankUnavailableException;
import com.fdplatform.orchestrator.service.exception.DepositNotFoundException;
import com.fdplatform.orchestrator.testsupport.TestFixtures;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * Orchestration rules in isolation. The bank is a mock, so these tests can
 * express failure modes - a create that times out, a lost duplicate race - that
 * are awkward to produce over a real socket.
 */
@ExtendWith(MockitoExtension.class)
class DepositServiceTest {

    private static final String IDEMPOTENCY_KEY = "unit-test-key-001";

    @Mock
    private BankConnector bankConnector;

    private CircuitBreaker circuitBreaker;
    private DepositService depositService;
    private String expectedRef;

    @BeforeEach
    void setUp() {
        TransactionReferenceGenerator referenceGenerator = new TransactionReferenceGenerator();
        expectedRef = referenceGenerator.generate(TestFixtures.CLIENT_ID, IDEMPOTENCY_KEY);

        circuitBreaker = CircuitBreaker.of("test", CircuitBreakerConfig.custom()
                .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                .slidingWindowSize(5)
                .minimumNumberOfCalls(5)
                .failureRateThreshold(100)
                .waitDurationInOpenState(Duration.ofSeconds(30))
                .recordExceptions(
                        com.fdplatform.orchestrator.bank.exception.BankTechnicalException.class,
                        com.fdplatform.orchestrator.service.exception.DepositPendingException.class)
                .build());

        depositService = new DepositService(bankConnector, referenceGenerator, circuitBreaker);
    }

    // ==================================================================
    // Status first
    // ==================================================================

    @Nested
    @DisplayName("status first, create second")
    class StatusFirst {

        @Test
        @DisplayName("checks the bank status before every create")
        void alwaysChecksStatusBeforeCreating() {
            when(bankConnector.fetchTransaction(expectedRef)).thenReturn(BankLookupResult.notFound());
            when(bankConnector.createFixedDeposit(any())).thenReturn(TestFixtures.bankSuccess(expectedRef));

            depositService.createDeposit(TestFixtures.command(IDEMPOTENCY_KEY));

            var inOrder = org.mockito.Mockito.inOrder(bankConnector);
            inOrder.verify(bankConnector).fetchTransaction(expectedRef);
            inOrder.verify(bankConnector).createFixedDeposit(any());
        }

        @Test
        @DisplayName("creates nothing when the bank already holds a result")
        void replaysWithoutCreating() {
            when(bankConnector.fetchTransaction(expectedRef))
                    .thenReturn(BankLookupResult.found(TestFixtures.bankSuccess(expectedRef)));

            DepositOutcome outcome = depositService.createDeposit(TestFixtures.command(IDEMPOTENCY_KEY));

            assertThat(outcome.created()).isFalse();
            assertThat(outcome.response().status()).isEqualTo(DepositStatus.SUCCESS);
            assertThat(outcome.response().transactionRef()).isEqualTo(expectedRef);

            verify(bankConnector, never()).createFixedDeposit(any());
        }

        @Test
        @DisplayName("replays a recorded business failure too")
        void replaysRecordedFailure() {
            when(bankConnector.fetchTransaction(expectedRef))
                    .thenReturn(BankLookupResult.found(TestFixtures.bankFailure(expectedRef)));

            DepositOutcome outcome = depositService.createDeposit(TestFixtures.command(IDEMPOTENCY_KEY));

            assertThat(outcome.response().status()).isEqualTo(DepositStatus.FAILED);
            assertThat(outcome.response().failureReason()).isEqualTo("INSUFFICIENT_FUNDS");
            verify(bankConnector, never()).createFixedDeposit(any());
        }

        @Test
        @DisplayName("sends the derived reference, not a client supplied one")
        void sendsDerivedReferenceToTheBank() {
            when(bankConnector.fetchTransaction(expectedRef)).thenReturn(BankLookupResult.notFound());
            when(bankConnector.createFixedDeposit(any())).thenReturn(TestFixtures.bankSuccess(expectedRef));

            depositService.createDeposit(TestFixtures.command(IDEMPOTENCY_KEY));

            ArgumentCaptor<BankFdCreateRequest> captor = ArgumentCaptor.forClass(BankFdCreateRequest.class);
            verify(bankConnector).createFixedDeposit(captor.capture());

            BankFdCreateRequest sent = captor.getValue();
            assertThat(sent.transactionRef()).isEqualTo(expectedRef);
            assertThat(sent.sourceAccount()).isEqualTo(TestFixtures.SOURCE_ACCOUNT);
            assertThat(sent.amount()).isEqualByComparingTo(TestFixtures.NORMAL_AMOUNT);
            assertThat(sent.tenureMonths()).isEqualTo(12);
        }
    }

    // ==================================================================
    // Timeout recovery - the highest risk path
    // ==================================================================

    @Nested
    @DisplayName("timeout recovery")
    class TimeoutRecovery {

        @Test
        @DisplayName("a create that times out reports PENDING and is never retried")
        void createTimeoutBecomesPendingWithoutRetry() {
            when(bankConnector.fetchTransaction(expectedRef)).thenReturn(BankLookupResult.notFound());
            when(bankConnector.createFixedDeposit(any()))
                    .thenThrow(BankTimeoutException.readTimeout(BankOperation.CREATE_FD, null));

            DepositOutcome outcome = depositService.createDeposit(TestFixtures.command(IDEMPOTENCY_KEY));

            assertThat(outcome.response().status()).isEqualTo(DepositStatus.PENDING);
            assertThat(outcome.response().transactionRef()).isEqualTo(expectedRef);
            assertThat(outcome.response().maskedFdAccountNumber()).isNull();

            // The single most important assertion in this suite.
            verify(bankConnector, times(1)).createFixedDeposit(any());
        }

        @Test
        @DisplayName("a PENDING create does not re-read the status, so the retry can resolve it")
        void pendingDoesNotImmediatelyReResolve() {
            when(bankConnector.fetchTransaction(expectedRef)).thenReturn(BankLookupResult.notFound());
            when(bankConnector.createFixedDeposit(any()))
                    .thenThrow(BankTimeoutException.readTimeout(BankOperation.CREATE_FD, null));

            depositService.createDeposit(TestFixtures.command(IDEMPOTENCY_KEY));

            // Exactly one status read: the one that preceded the create. Reading
            // again here would race the bank's own slow write and report SUCCESS
            // or NOT_FOUND essentially at random.
            verify(bankConnector, times(1)).fetchTransaction(expectedRef);
        }

        @Test
        @DisplayName("the retry after a PENDING finds the recorded result and creates nothing")
        void retryAfterPendingResolvesViaStatus() {
            when(bankConnector.fetchTransaction(expectedRef))
                    .thenReturn(BankLookupResult.notFound())
                    .thenReturn(BankLookupResult.found(TestFixtures.bankSuccess(expectedRef)));
            when(bankConnector.createFixedDeposit(any()))
                    .thenThrow(BankTimeoutException.readTimeout(BankOperation.CREATE_FD, null));

            DepositOutcome first = depositService.createDeposit(TestFixtures.command(IDEMPOTENCY_KEY));
            DepositOutcome second = depositService.createDeposit(TestFixtures.command(IDEMPOTENCY_KEY));

            assertThat(first.response().status()).isEqualTo(DepositStatus.PENDING);
            assertThat(second.response().status()).isEqualTo(DepositStatus.SUCCESS);
            assertThat(second.response().transactionRef()).isEqualTo(first.response().transactionRef());
            assertThat(second.created()).isFalse();

            // Still only the one create across both attempts.
            verify(bankConnector, times(1)).createFixedDeposit(any());
        }

        @Test
        @DisplayName("an unreadable create response is PENDING, not FAILED")
        void malformedCreateResponseBecomesPending() {
            when(bankConnector.fetchTransaction(expectedRef)).thenReturn(BankLookupResult.notFound());
            when(bankConnector.createFixedDeposit(any()))
                    .thenThrow(BankProtocolException.unreadableBody(BankOperation.CREATE_FD, null));

            DepositOutcome outcome = depositService.createDeposit(TestFixtures.command(IDEMPOTENCY_KEY));

            assertThat(outcome.response().status()).isEqualTo(DepositStatus.PENDING);
            verify(bankConnector, times(1)).createFixedDeposit(any());
        }
    }

    // ==================================================================
    // Duplicate prevention
    // ==================================================================

    @Nested
    @DisplayName("duplicate prevention")
    class DuplicatePrevention {

        @Test
        @DisplayName("a 409 is resolved by reading the winner's result, not by retrying")
        void duplicateIsResolvedByStatusRead() {
            when(bankConnector.fetchTransaction(expectedRef))
                    .thenReturn(BankLookupResult.notFound())
                    .thenReturn(BankLookupResult.found(TestFixtures.bankSuccess(expectedRef)));
            when(bankConnector.createFixedDeposit(any()))
                    .thenThrow(new BankDuplicateTransactionException(expectedRef));

            DepositOutcome outcome = depositService.createDeposit(TestFixtures.command(IDEMPOTENCY_KEY));

            assertThat(outcome.response().status()).isEqualTo(DepositStatus.SUCCESS);
            assertThat(outcome.created()).isFalse();
            assertThat(outcome.response().maskedFdAccountNumber()).isEqualTo("****1234");

            verify(bankConnector, times(1)).createFixedDeposit(any());
            verify(bankConnector, times(2)).fetchTransaction(expectedRef);
        }

        @Test
        @DisplayName("a 409 whose record cannot be read becomes PENDING, never a second create")
        void unresolvableDuplicateBecomesPending() {
            when(bankConnector.fetchTransaction(expectedRef)).thenReturn(BankLookupResult.notFound());
            when(bankConnector.createFixedDeposit(any()))
                    .thenThrow(new BankDuplicateTransactionException(expectedRef));

            DepositOutcome outcome = depositService.createDeposit(TestFixtures.command(IDEMPOTENCY_KEY));

            assertThat(outcome.response().status()).isEqualTo(DepositStatus.PENDING);
            verify(bankConnector, times(1)).createFixedDeposit(any());
        }

        @Test
        @DisplayName("a 409 followed by a failing status read becomes PENDING")
        void duplicateWithUnreachableBankBecomesPending() {
            when(bankConnector.fetchTransaction(expectedRef))
                    .thenReturn(BankLookupResult.notFound())
                    .thenThrow(BankUnavailableException.notReachable(BankOperation.STATUS_READ, null));
            when(bankConnector.createFixedDeposit(any()))
                    .thenThrow(new BankDuplicateTransactionException(expectedRef));

            DepositOutcome outcome = depositService.createDeposit(TestFixtures.command(IDEMPOTENCY_KEY));

            assertThat(outcome.response().status()).isEqualTo(DepositStatus.PENDING);
            verify(bankConnector, times(1)).createFixedDeposit(any());
        }
    }

    // ==================================================================
    // Bank down
    // ==================================================================

    @Nested
    @DisplayName("bank unavailable")
    class BankDown {

        @Test
        @DisplayName("a 503 on create surfaces as BANK_UNAVAILABLE, not PENDING")
        void serviceUnavailableIsCertainFailure() {
            when(bankConnector.fetchTransaction(expectedRef)).thenReturn(BankLookupResult.notFound());
            when(bankConnector.createFixedDeposit(any()))
                    .thenThrow(BankUnavailableException.serviceUnavailable(BankOperation.CREATE_FD));

            assertThatExceptionOfType(BankUnavailableException.class)
                    .isThrownBy(() -> depositService.createDeposit(TestFixtures.command(IDEMPOTENCY_KEY)));

            verify(bankConnector, times(1)).createFixedDeposit(any());
        }

        @Test
        @DisplayName("a failing status read never leads to a blind create")
        void failedStatusReadDoesNotCreate() {
            when(bankConnector.fetchTransaction(expectedRef))
                    .thenThrow(BankUnavailableException.notReachable(BankOperation.STATUS_READ, null));

            assertThatExceptionOfType(BankUnavailableException.class)
                    .isThrownBy(() -> depositService.createDeposit(TestFixtures.command(IDEMPOTENCY_KEY)));

            // Creating here would be a duplicate waiting to happen: we have no
            // idea whether a previous attempt already succeeded.
            verify(bankConnector, never()).createFixedDeposit(any());
        }
    }

    // ==================================================================
    // Masking
    // ==================================================================

    @Nested
    @DisplayName("masking")
    class Masking {

        @Test
        @DisplayName("never returns a full account number")
        void masksBothAccounts() {
            when(bankConnector.fetchTransaction(expectedRef)).thenReturn(BankLookupResult.notFound());
            when(bankConnector.createFixedDeposit(any()))
                    .thenReturn(new BankFdTransactionResponse(expectedRef, "SUCCESS", "FD9000001234", null));

            DepositResponse response =
                    depositService.createDeposit(TestFixtures.command(IDEMPOTENCY_KEY)).response();

            assertThat(response.maskedSourceAccount()).isEqualTo("****7890");
            assertThat(response.maskedFdAccountNumber()).isEqualTo("****1234");
            assertThat(response.toString()).doesNotContain(TestFixtures.SOURCE_ACCOUNT, "FD9000001234");
        }

        @Test
        @DisplayName("a failed deposit exposes no FD account at all")
        void failedDepositHasNoFdAccount() {
            when(bankConnector.fetchTransaction(expectedRef)).thenReturn(BankLookupResult.notFound());
            when(bankConnector.createFixedDeposit(any())).thenReturn(TestFixtures.bankFailure(expectedRef));

            DepositResponse response =
                    depositService.createDeposit(TestFixtures.command(IDEMPOTENCY_KEY)).response();

            assertThat(response.maskedFdAccountNumber()).isNull();
            assertThat(response.failureReason()).isEqualTo("INSUFFICIENT_FUNDS");
        }
    }

    // ==================================================================
    // Circuit breaker interaction
    // ==================================================================

    @Nested
    @DisplayName("circuit breaker")
    class Breaker {

        @Test
        @DisplayName("opens after five consecutive technical failures")
        void opensAfterFiveTechnicalFailures() {
            when(bankConnector.fetchTransaction(anyString()))
                    .thenThrow(BankUnavailableException.notReachable(BankOperation.STATUS_READ, null));

            for (int i = 0; i < 5; i++) {
                assertThatExceptionOfType(BankUnavailableException.class)
                        .isThrownBy(() -> depositService.createDeposit(TestFixtures.command(IDEMPOTENCY_KEY)));
            }

            assertThat(circuitBreaker.getState()).isEqualTo(CircuitBreaker.State.OPEN);

            assertThatExceptionOfType(CallNotPermittedException.class)
                    .isThrownBy(() -> depositService.createDeposit(TestFixtures.command(IDEMPOTENCY_KEY)));
        }

        @Test
        @DisplayName("a business rejection never moves the breaker")
        void businessFailuresAreIgnored() {
            when(bankConnector.fetchTransaction(anyString()))
                    .thenReturn(BankLookupResult.found(TestFixtures.bankFailure(expectedRef)));

            for (int i = 0; i < 10; i++) {
                depositService.createDeposit(TestFixtures.command(IDEMPOTENCY_KEY));
            }

            assertThat(circuitBreaker.getState()).isEqualTo(CircuitBreaker.State.CLOSED);
        }

        @Test
        @DisplayName("one success inside the window keeps the breaker closed")
        void successResetsTheConsecutiveRun() {
            when(bankConnector.fetchTransaction(anyString()))
                    .thenThrow(BankUnavailableException.notReachable(BankOperation.STATUS_READ, null))
                    .thenThrow(BankUnavailableException.notReachable(BankOperation.STATUS_READ, null))
                    .thenReturn(BankLookupResult.found(TestFixtures.bankSuccess(expectedRef)))
                    .thenThrow(BankUnavailableException.notReachable(BankOperation.STATUS_READ, null))
                    .thenThrow(BankUnavailableException.notReachable(BankOperation.STATUS_READ, null));

            for (int i = 0; i < 5; i++) {
                try {
                    depositService.createDeposit(TestFixtures.command(IDEMPOTENCY_KEY));
                } catch (BankUnavailableException ignored) {
                    // expected for the failing attempts
                }
            }

            assertThat(circuitBreaker.getState()).isEqualTo(CircuitBreaker.State.CLOSED);
        }

        @Test
        @DisplayName("repeated PENDING outcomes do count as technical failures")
        void pendingCountsTowardsTheBreaker() {
            when(bankConnector.fetchTransaction(anyString())).thenReturn(BankLookupResult.notFound());
            when(bankConnector.createFixedDeposit(any()))
                    .thenThrow(BankTimeoutException.readTimeout(BankOperation.CREATE_FD, null));

            for (int i = 0; i < 5; i++) {
                assertThat(depositService.createDeposit(TestFixtures.command(IDEMPOTENCY_KEY))
                        .response().status()).isEqualTo(DepositStatus.PENDING);
            }

            // A bank that never answers in time is a sick bank, even though each
            // individual customer received a polite 202.
            assertThat(circuitBreaker.getState()).isEqualTo(CircuitBreaker.State.OPEN);
        }

        @Test
        @DisplayName("an open breaker rejects without touching the bank")
        void openBreakerSkipsTheBank() {
            circuitBreaker.transitionToOpenState();

            assertThatExceptionOfType(CallNotPermittedException.class)
                    .isThrownBy(() -> depositService.createDeposit(TestFixtures.command(IDEMPOTENCY_KEY)));

            verifyNoMoreInteractions(bankConnector);
        }
    }

    // ==================================================================
    // Status endpoint
    // ==================================================================

    @Nested
    @DisplayName("GET /v1/deposits/{ref}")
    class StatusEndpoint {

        @Test
        @DisplayName("returns the bank's recorded result")
        void returnsRecordedResult() {
            when(bankConnector.fetchTransaction("FD0123456789abcdef01"))
                    .thenReturn(BankLookupResult.found(TestFixtures.bankSuccess("FD0123456789abcdef01")));

            DepositResponse response = depositService.getDeposit("FD0123456789abcdef01");

            assertThat(response.status()).isEqualTo(DepositStatus.SUCCESS);
            assertThat(response.maskedFdAccountNumber()).isEqualTo("****1234");
            // The service is stateless, so it cannot know the original request.
            assertThat(response.maskedSourceAccount()).isNull();
            assertThat(response.amount()).isNull();
        }

        @Test
        @DisplayName("an unknown reference is a 404, not an error")
        void unknownReferenceThrowsNotFound() {
            when(bankConnector.fetchTransaction("FD0123456789abcdef01"))
                    .thenReturn(BankLookupResult.notFound());

            assertThatExceptionOfType(DepositNotFoundException.class)
                    .isThrownBy(() -> depositService.getDeposit("FD0123456789abcdef01"));
        }

        @Test
        @DisplayName("an unknown reference does not move the circuit breaker")
        void unknownReferenceIsNotATechnicalFailure() {
            when(bankConnector.fetchTransaction(anyString())).thenReturn(BankLookupResult.notFound());

            for (int i = 0; i < 10; i++) {
                try {
                    depositService.getDeposit("FD0123456789abcdef01");
                } catch (DepositNotFoundException ignored) {
                    // expected
                }
            }

            assertThat(circuitBreaker.getState()).isEqualTo(CircuitBreaker.State.CLOSED);
        }
    }
}
