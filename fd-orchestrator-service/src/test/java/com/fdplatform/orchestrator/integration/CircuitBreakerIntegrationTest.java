package com.fdplatform.orchestrator.integration;

import java.time.Duration;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import com.fdplatform.orchestrator.testsupport.AbstractBankIntegrationTest;
import com.fdplatform.orchestrator.testsupport.TestFixtures;

import static org.assertj.core.api.Assertions.assertThat;

/** Breaker behaviour wired exactly as it is configured in application.yaml. */
class CircuitBreakerIntegrationTest extends AbstractBankIntegrationTest {

    @Test
    @DisplayName("is configured to open after five consecutive failures and stay open 30 seconds")
    void isConfiguredAsSpecified() {
        var config = bankCircuitBreaker.getCircuitBreakerConfig();

        assertThat(config.getSlidingWindowSize()).isEqualTo(5);
        assertThat(config.getMinimumNumberOfCalls()).isEqualTo(5);
        assertThat(config.getFailureRateThreshold()).isEqualTo(100.0f);
        assertThat(config.getWaitIntervalFunctionInOpenState().apply(1))
                .isEqualTo(Duration.ofSeconds(30).toMillis());
    }

    @Test
    @DisplayName("opens on the fifth consecutive technical failure and then fails fast")
    void opensAfterFiveConsecutiveTechnicalFailures() {
        stubCreateUnavailable();

        for (int attempt = 1; attempt <= 5; attempt++) {
            String key = "cb-it-trip-00000" + attempt;
            stubStatusNotFound(referenceFor(key));

            ResponseEntity<String> response = postDeposit(key, TestFixtures.BANK_DOWN_AMOUNT);

            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            assertThat(response.getBody())
                    .as("attempt %d should still reach the bank", attempt)
                    .contains("\"code\":\"BANK_UNAVAILABLE\"");
        }

        assertThat(bankCircuitBreaker.getState()).isEqualTo(CircuitBreaker.State.OPEN);

        String blockedKey = "cb-it-trip-0000006";
        stubStatusNotFound(referenceFor(blockedKey));

        ResponseEntity<String> blocked = postDeposit(blockedKey, TestFixtures.BANK_DOWN_AMOUNT);

        assertThat(blocked.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(blocked.getBody()).contains("\"code\":\"CIRCUIT_OPEN\"");
    }

    @Test
    @DisplayName("an open breaker makes no HTTP call at all")
    void openBreakerDoesNotTouchTheBank() {
        bankCircuitBreaker.transitionToOpenState();

        String key = "cb-it-blocked-0001";
        stubStatusNotFound(referenceFor(key));
        stubCreateSuccess(referenceFor(key), "FD9000001234");

        ResponseEntity<String> response = postDeposit(key, TestFixtures.NORMAL_AMOUNT);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response.getBody()).contains("\"code\":\"CIRCUIT_OPEN\"");

        // The whole point of the breaker: the struggling bank is left alone.
        verifyStatusCalled(referenceFor(key), 0);
        verifyCreateCalled(0);
    }

    @Test
    @DisplayName("the GET endpoint is protected by the same breaker")
    void statusEndpointIsAlsoProtected() {
        bankCircuitBreaker.transitionToOpenState();

        ResponseEntity<String> response = getDeposit(referenceFor("cb-it-get-0000001"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response.getBody()).contains("\"code\":\"CIRCUIT_OPEN\"");
    }

    @Test
    @DisplayName("business rejections never open the breaker, however many there are")
    void businessRejectionsDoNotOpenTheBreaker() {
        for (int attempt = 1; attempt <= 8; attempt++) {
            String key = "cb-it-business-000" + attempt;
            String ref = referenceFor(key);

            stubStatusNotFound(ref);
            stubCreateBusinessFailure(ref);

            ResponseEntity<String> response = postDeposit(key, TestFixtures.BUSINESS_FAILURE_AMOUNT);
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        }

        // Otherwise a handful of customers with insufficient funds could take
        // the whole deposit service offline.
        assertThat(bankCircuitBreaker.getState()).isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    @DisplayName("unknown references never open the breaker")
    void unknownReferencesDoNotOpenTheBreaker() {
        for (int attempt = 1; attempt <= 8; attempt++) {
            String ref = referenceFor("cb-it-unknown-0" + String.format("%03d", attempt));
            stubStatusNotFound(ref);

            assertThat(getDeposit(ref).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        }

        assertThat(bankCircuitBreaker.getState()).isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    @DisplayName("a success inside the window keeps the breaker closed")
    void intermittentSuccessKeepsTheBreakerClosed() {
        for (int attempt = 1; attempt <= 8; attempt++) {
            String key = "cb-it-mixed-00000" + attempt;
            String ref = referenceFor(key);

            stubStatusNotFound(ref);

            if (attempt % 3 == 0) {
                stubCreateSuccess(ref, "FD9000001234");
                assertThat(postDeposit(key, TestFixtures.NORMAL_AMOUNT).getStatusCode())
                        .isEqualTo(HttpStatus.CREATED);
            } else {
                stubCreateUnavailable();
                assertThat(postDeposit(key, TestFixtures.BANK_DOWN_AMOUNT).getStatusCode())
                        .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            }
        }

        assertThat(bankCircuitBreaker.getState()).isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    @DisplayName("a half open probe closes the breaker once the bank recovers")
    void recoversThroughHalfOpen() {
        bankCircuitBreaker.transitionToOpenState();
        bankCircuitBreaker.transitionToHalfOpenState();

        String key = "cb-it-recover-0001";
        String ref = referenceFor(key);
        stubStatusNotFound(ref);
        stubCreateSuccess(ref, "FD9000009999");

        ResponseEntity<String> response = postDeposit(key, TestFixtures.NORMAL_AMOUNT);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(bankCircuitBreaker.getState()).isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    @DisplayName("a failing half open probe re-opens the breaker")
    void failingProbeReopensTheBreaker() {
        bankCircuitBreaker.transitionToOpenState();
        bankCircuitBreaker.transitionToHalfOpenState();

        String key = "cb-it-reopen-00001";
        String ref = referenceFor(key);
        stubStatusNotFound(ref);
        stubCreateUnavailable();

        postDeposit(key, TestFixtures.BANK_DOWN_AMOUNT);

        assertThat(bankCircuitBreaker.getState()).isEqualTo(CircuitBreaker.State.OPEN);
    }

    @Test
    @DisplayName("the breaker state is visible to operators through actuator")
    void breakerIsObservable() {
        ResponseEntity<String> health =
                restTemplate.getForEntity(baseUrl() + "/actuator/health", String.class);

        assertThat(health.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(health.getBody()).contains("bankClient");
    }
}
