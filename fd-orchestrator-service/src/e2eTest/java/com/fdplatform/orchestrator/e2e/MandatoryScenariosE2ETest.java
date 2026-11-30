package com.fdplatform.orchestrator.e2e;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.stream.Collectors;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;

import com.fdplatform.orchestrator.api.DepositController;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The eleven mandatory scenarios, end to end, against the real Fake Bank.
 *
 * <p>Nothing is stubbed. Amount 13 fails because the bank's own
 * {@code FixedDepositService} decides to fail it; amount 999 is slow because the
 * bank really does {@code Thread.sleep(5000)}.
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class MandatoryScenariosE2ETest extends AbstractRealBankE2ETest {

    // ==================================================================
    // 1. Normal success with amount 25000
    // ==================================================================

    @Test
    @Order(1)
    @DisplayName("1 - a 25000 deposit succeeds and returns a masked FD account")
    void normalSuccess() {
        String key = "e2e-mandatory-0001";
        String ref = referenceFor(key);

        ResponseEntity<String> response = postDeposit(key, E2EFixtures.NORMAL);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(response.getBody()).contains("\"status\":\"SUCCESS\"");
        assertThat(response.getBody()).contains("\"transactionRef\":\"" + ref + "\"");
        assertThat(response.getBody()).contains("\"maskedSourceAccount\":\"****7890\"");

        String masked = jsonField(response.getBody(), "maskedFdAccountNumber");
        assertThat(masked).startsWith("****").hasSize(8);

        // The bank really did record it.
        ResponseEntity<String> atBank = readBankDirectly(ref);
        assertThat(atBank.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(atBank.getBody()).contains("\"status\":\"SUCCESS\"");
    }

    // ==================================================================
    // 2. Same-request retry without duplicate FD creation
    // ==================================================================

    @Test
    @Order(2)
    @DisplayName("2 - repeating the same request returns the original deposit, not a new one")
    void sameRequestRetryCreatesNoDuplicate() {
        String key = "e2e-mandatory-0002";
        String ref = referenceFor(key);

        ResponseEntity<String> first = postDeposit(key, E2EFixtures.NORMAL);
        ResponseEntity<String> second = postDeposit(key, E2EFixtures.NORMAL);
        ResponseEntity<String> third = postDeposit(key, E2EFixtures.NORMAL);

        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(third.getStatusCode()).isEqualTo(HttpStatus.OK);

        String account = jsonField(first.getBody(), "maskedFdAccountNumber");

        // Same reference and the very same FD account every time: the bank's
        // account sequence did not advance, so no second deposit was booked.
        assertThat(jsonField(second.getBody(), "transactionRef")).isEqualTo(ref);
        assertThat(jsonField(second.getBody(), "maskedFdAccountNumber")).isEqualTo(account);
        assertThat(jsonField(third.getBody(), "maskedFdAccountNumber")).isEqualTo(account);

        assertThat(second.getBody()).contains("already exists for this Idempotency-Key");
    }

    // ==================================================================
    // 3. Business failure with amount 13
    // ==================================================================

    @Test
    @Order(3)
    @DisplayName("3 - amount 13 is rejected by the bank with INSUFFICIENT_FUNDS")
    void businessFailure() {
        String key = "e2e-mandatory-0003";
        String ref = referenceFor(key);

        ResponseEntity<String> response = postDeposit(key, E2EFixtures.BUSINESS_FAILURE);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).contains("\"status\":\"FAILED\"");
        assertThat(response.getBody()).contains("\"failureReason\":\"INSUFFICIENT_FUNDS\"");
        assertThat(response.getBody()).doesNotContain("maskedFdAccountNumber");

        // A recorded failure is replayed, never quietly retried into a success.
        ResponseEntity<String> retry = postDeposit(key, E2EFixtures.BUSINESS_FAILURE);
        assertThat(retry.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(retry.getBody()).contains("\"status\":\"FAILED\"");
        assertThat(jsonField(retry.getBody(), "transactionRef")).isEqualTo(ref);
    }

    // ==================================================================
    // 4. Amount 999 returns PENDING because the bank is slow
    // ==================================================================

    @Test
    @Order(4)
    @DisplayName("4 - amount 999 returns PENDING at the read timeout, not an error")
    void slowBankReturnsPending() {
        String key = "e2e-mandatory-0004";
        String ref = referenceFor(key);

        Instant start = Instant.now();
        ResponseEntity<String> response = postDeposit(key, E2EFixtures.SLOW_BANK);
        Duration elapsed = Duration.between(start, Instant.now());

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(response.getBody()).contains("\"status\":\"PENDING\"");
        assertThat(response.getBody()).contains("\"transactionRef\":\"" + ref + "\"");

        // No claim is made about an FD that may or may not exist yet.
        assertThat(response.getBody()).doesNotContain("maskedFdAccountNumber");
        assertThat(response.getBody()).doesNotContain("\"failureReason\"");

        // Released at the 2 second read timeout, well before the bank's 5 second sleep.
        assertThat(elapsed).isBetween(Duration.ofMillis(1_500), Duration.ofMillis(4_500));
    }

    // ==================================================================
    // 5. Retrying amount 999 returns the recorded SUCCESS
    // ==================================================================

    @Test
    @Order(5)
    @DisplayName("5 - retrying the 999 deposit discovers the recorded SUCCESS without creating again")
    void retryAfterPendingFindsRecordedSuccess() throws Exception {
        String key = "e2e-mandatory-0005";
        String ref = referenceFor(key);

        ResponseEntity<String> pending = postDeposit(key, E2EFixtures.SLOW_BANK);
        assertThat(pending.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(pending.getBody()).contains("\"status\":\"PENDING\"");

        // The bank recorded the deposit before it started sleeping, so the
        // status read resolves it immediately.
        ResponseEntity<String> retry = postDeposit(key, E2EFixtures.SLOW_BANK);

        assertThat(retry.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(retry.getBody()).contains("\"status\":\"SUCCESS\"");
        assertThat(jsonField(retry.getBody(), "transactionRef")).isEqualTo(ref);
        assertThat(jsonField(retry.getBody(), "maskedFdAccountNumber")).startsWith("****");
        assertThat(retry.getBody()).contains("already exists for this Idempotency-Key");

        // Let the bank's sleeping thread finish, then confirm there is still
        // exactly one record under this reference.
        Thread.sleep(5_500);

        ResponseEntity<String> atBank = readBankDirectly(ref);
        assertThat(atBank.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(jsonField(atBank.getBody(), "fdAccountNumber"))
                .endsWith(jsonField(retry.getBody(), "maskedFdAccountNumber").substring(4));
    }

    // ==================================================================
    // 6. Amount 500 returns BANK_UNAVAILABLE
    // ==================================================================

    @Test
    @Order(6)
    @DisplayName("6 - amount 500 returns BANK_UNAVAILABLE and records nothing")
    void bankUnavailable() {
        String key = "e2e-mandatory-0006";
        String ref = referenceFor(key);

        ResponseEntity<String> response = postDeposit(key, E2EFixtures.BANK_DOWN);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response.getBody()).contains("\"code\":\"BANK_UNAVAILABLE\"");
        assertThat(response.getBody()).contains("was not created");

        // The bank genuinely has no record, which is why reporting a certain
        // failure rather than PENDING is safe here.
        assertThat(readBankDirectly(ref).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    // ==================================================================
    // 7. Circuit breaker opens after five consecutive technical failures
    // ==================================================================

    @Test
    @Order(7)
    @DisplayName("7 - five consecutive technical failures open the breaker for 30 seconds")
    void circuitBreakerOpensAfterFiveFailures() {
        for (int attempt = 1; attempt <= 5; attempt++) {
            ResponseEntity<String> response =
                    postDeposit("e2e-mandatory-07" + String.format("%02d", attempt), E2EFixtures.BANK_DOWN);

            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            assertThat(response.getBody())
                    .as("attempt %d must still reach the bank", attempt)
                    .contains("\"code\":\"BANK_UNAVAILABLE\"");
        }

        assertThat(bankCircuitBreaker.getState()).isEqualTo(CircuitBreaker.State.OPEN);

        // The sixth attempt is rejected without the bank being contacted, and a
        // perfectly healthy request is rejected too - that is the point.
        ResponseEntity<String> blocked = postDeposit("e2e-mandatory-0799", E2EFixtures.NORMAL);

        assertThat(blocked.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(blocked.getBody()).contains("\"code\":\"CIRCUIT_OPEN\"");
        assertThat(readBankDirectly(referenceFor("e2e-mandatory-0799")).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);

        assertThat(bankCircuitBreaker.getCircuitBreakerConfig()
                .getWaitIntervalFunctionInOpenState().apply(1))
                .isEqualTo(Duration.ofSeconds(30).toMillis());
    }

    // ==================================================================
    // 8. Invalid tenure
    // ==================================================================

    @Test
    @Order(8)
    @DisplayName("8 - an invalid tenure is rejected before the bank is contacted")
    void invalidTenure() {
        String key = "e2e-mandatory-0008";

        ResponseEntity<String> response = postDeposit(key, E2EFixtures.CLIENT_ID,
                E2EFixtures.requestJson(E2EFixtures.NORMAL, 3));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody()).contains("\"code\":\"VALIDATION_ERROR\"");
        assertThat(response.getBody()).contains("tenureMonths must be between 6 and 120");

        assertThat(readBankDirectly(referenceFor(key)).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    // ==================================================================
    // 9. Missing Idempotency-Key
    // ==================================================================

    @Test
    @Order(9)
    @DisplayName("9 - a missing Idempotency-Key is a 400 and nothing is attempted")
    void missingIdempotencyKey() {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.add(DepositController.CLIENT_ID_HEADER, E2EFixtures.CLIENT_ID);

        ResponseEntity<String> response = restTemplate.exchange(
                baseUrl() + "/v1/deposits", HttpMethod.POST,
                new HttpEntity<>(E2EFixtures.requestJson(E2EFixtures.NORMAL, 12), headers), String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody()).contains("\"code\":\"MISSING_HEADER\"");
        assertThat(response.getBody()).contains("Idempotency-Key");
    }

    // ==================================================================
    // 10. Unknown transaction reference
    // ==================================================================

    @Test
    @Order(10)
    @DisplayName("10 - an unknown transaction reference is a 404")
    void unknownTransactionReference() {
        ResponseEntity<String> response = getDeposit("FD0000000000000000ff");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(response.getBody()).contains("\"code\":\"TRANSACTION_NOT_FOUND\"");
        assertThat(response.getBody()).contains("FD0000000000000000ff");
    }

    // ==================================================================
    // 11. Full account numbers never appear in logs
    // ==================================================================

    @Test
    @Order(11)
    @DisplayName("11 - a full end to end deposit never writes an account number to the log")
    void accountNumbersNeverReachTheLog() {
        Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        root.addAppender(appender);

        try {
            String key = "e2e-mandatory-0011";

            ResponseEntity<String> created = postDeposit(key, E2EFixtures.NORMAL);
            assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);

            String ref = referenceFor(key);
            getDeposit(ref);

            // The real FD account number the bank generated.
            String fdAccount = jsonField(readBankDirectly(ref).getBody(), "fdAccountNumber");
            assertThat(fdAccount).isNotBlank();

            List<String> lines = appender.list.stream()
                    .map(ILoggingEvent::getFormattedMessage)
                    .collect(Collectors.toList());
            String log = String.join("\n", lines);

            assertThat(log)
                    .as("the funding account must never appear in full")
                    .doesNotContain(E2EFixtures.SOURCE_ACCOUNT);
            assertThat(log)
                    .as("the generated FD account must never appear in full")
                    .doesNotContain(fdAccount);
            assertThat(log).doesNotContain("50123456");

            // Still useful: the reference and the masked account are there.
            assertThat(log).contains(ref);
            assertThat(log).contains("****7890");

        } finally {
            root.detachAppender(appender);
            appender.stop();
        }
    }
}
