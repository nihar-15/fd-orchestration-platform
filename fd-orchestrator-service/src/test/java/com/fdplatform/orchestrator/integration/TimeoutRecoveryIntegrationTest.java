package com.fdplatform.orchestrator.integration;

import java.time.Duration;
import java.time.Instant;

import com.github.tomakehurst.wiremock.stubbing.Scenario;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.TestPropertySource;

import com.fdplatform.orchestrator.testsupport.AbstractBankIntegrationTest;
import com.fdplatform.orchestrator.testsupport.TestFixtures;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * The scenario that justifies this whole design: the bank accepts a create,
 * records it, and only then fails to answer in time.
 *
 * <p>The read timeout is shortened to 600 ms so the suite stays quick. The
 * behaviour under test is identical at the production default of 2 seconds -
 * only the wall clock changes.
 */
@TestPropertySource(properties = {
        "fdplatform.bank.read-timeout=600ms",
        "fdplatform.bank.connect-timeout=500ms"
})
class TimeoutRecoveryIntegrationTest extends AbstractBankIntegrationTest {

    private static final int DELAY_LONGER_THAN_TIMEOUT_MS = 2_000;

    @Test
    @DisplayName("a create that outruns the read timeout returns 202 PENDING")
    void slowCreateReturnsPending() {
        String key = "timeout-it-0000001";
        String ref = referenceFor(key);

        stubStatusNotFound(ref);
        BANK.stubFor(post(urlEqualTo(CREATE_PATH))
                .willReturn(jsonResponse(200, TestFixtures.bankSuccessJson(ref, "FD9000001236"))
                        .withFixedDelay(DELAY_LONGER_THAN_TIMEOUT_MS)));

        ResponseEntity<String> response = postDeposit(key, TestFixtures.SLOW_BANK_AMOUNT);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(response.getBody()).contains("\"status\":\"PENDING\"");
        assertThat(response.getBody()).contains("\"transactionRef\":\"" + ref + "\"");
        // Nothing is claimed about an FD that may or may not exist.
        assertThat(response.getBody()).doesNotContain("maskedFdAccountNumber");
    }

    @Test
    @DisplayName("the caller is released at the timeout, not when the bank finally answers")
    void pendingIsReturnedPromptly() {
        String key = "timeout-it-0000002";
        String ref = referenceFor(key);

        stubStatusNotFound(ref);
        BANK.stubFor(post(urlEqualTo(CREATE_PATH))
                .willReturn(jsonResponse(200, TestFixtures.bankSuccessJson(ref, "FD9000001236"))
                        .withFixedDelay(DELAY_LONGER_THAN_TIMEOUT_MS)));

        Instant start = Instant.now();
        postDeposit(key, TestFixtures.SLOW_BANK_AMOUNT);
        Duration elapsed = Duration.between(start, Instant.now());

        assertThat(elapsed).isLessThan(Duration.ofMillis(DELAY_LONGER_THAN_TIMEOUT_MS));
        assertThat(elapsed).isGreaterThanOrEqualTo(Duration.ofMillis(500));
    }

    @Test
    @DisplayName("a timed out create is issued exactly once, never retried")
    void timedOutCreateIsNeverRetried() {
        String key = "timeout-it-0000003";
        String ref = referenceFor(key);

        stubStatusNotFound(ref);
        BANK.stubFor(post(urlEqualTo(CREATE_PATH))
                .willReturn(jsonResponse(200, TestFixtures.bankSuccessJson(ref, "FD9000001236"))
                        .withFixedDelay(DELAY_LONGER_THAN_TIMEOUT_MS)));

        postDeposit(key, TestFixtures.SLOW_BANK_AMOUNT);

        // The bank almost certainly created the deposit. A second POST here
        // would be a duplicate fixed deposit with real customer money in it.
        verifyCreateCalled(1);
    }

    @Test
    @DisplayName("retrying after a PENDING resolves to the recorded SUCCESS without creating again")
    void retryAfterTimeoutResolvesToRecordedResult() {
        String key = "timeout-it-0000004";
        String ref = referenceFor(key);

        // Attempt 1: the bank has no record yet, and the create hangs.
        BANK.stubFor(get(urlEqualTo(STATUS_PATH + ref))
                .inScenario("slow").whenScenarioStateIs(Scenario.STARTED)
                .willReturn(jsonResponse(404, TestFixtures.bankErrorJson("NOT_FOUND")))
                .willSetStateTo("recorded"));
        // Attempt 2: the bank's record is now visible.
        BANK.stubFor(get(urlEqualTo(STATUS_PATH + ref))
                .inScenario("slow").whenScenarioStateIs("recorded")
                .willReturn(jsonResponse(200, TestFixtures.bankSuccessJson(ref, "FD9000001236"))));
        BANK.stubFor(post(urlEqualTo(CREATE_PATH))
                .willReturn(jsonResponse(200, TestFixtures.bankSuccessJson(ref, "FD9000001236"))
                        .withFixedDelay(DELAY_LONGER_THAN_TIMEOUT_MS)));

        ResponseEntity<String> first = postDeposit(key, TestFixtures.SLOW_BANK_AMOUNT);
        ResponseEntity<String> second = postDeposit(key, TestFixtures.SLOW_BANK_AMOUNT);

        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(first.getBody()).contains("\"status\":\"PENDING\"");

        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(second.getBody()).contains("\"status\":\"SUCCESS\"", "\"maskedFdAccountNumber\":\"****1236\"");
        assertThat(second.getBody()).contains("\"transactionRef\":\"" + ref + "\"");

        // Still exactly one create across both customer attempts.
        verifyCreateCalled(1);
    }

    @Test
    @DisplayName("a status read that times out is a 504 on GET, never a false 404")
    void slowStatusReadOnGetIsTimeoutNotNotFound() {
        String ref = referenceFor("timeout-it-0000005");

        BANK.stubFor(get(urlEqualTo(STATUS_PATH + ref))
                .willReturn(jsonResponse(200, TestFixtures.bankSuccessJson(ref, "FD9000001236"))
                        .withFixedDelay(DELAY_LONGER_THAN_TIMEOUT_MS)));

        ResponseEntity<String> response = getDeposit(ref);

        // Reporting "no such deposit" here would be a lie that could push a
        // customer into booking the same deposit twice.
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.GATEWAY_TIMEOUT);
        assertThat(response.getBody()).contains("\"code\":\"BANK_TIMEOUT\"");
    }

    @Test
    @DisplayName("a slow status read before a create never produces a blind create")
    void slowStatusReadDoesNotCreate() {
        String key = "timeout-it-0000006";
        String ref = referenceFor(key);

        BANK.stubFor(get(urlEqualTo(STATUS_PATH + ref))
                .willReturn(jsonResponse(404, TestFixtures.bankErrorJson("NOT_FOUND"))
                        .withFixedDelay(DELAY_LONGER_THAN_TIMEOUT_MS)));

        ResponseEntity<String> response = postDeposit(key, TestFixtures.NORMAL_AMOUNT);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.GATEWAY_TIMEOUT);
        verifyCreateCalled(0);
    }
}
