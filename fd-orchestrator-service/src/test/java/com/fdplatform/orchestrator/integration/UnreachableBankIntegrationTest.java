package com.fdplatform.orchestrator.integration;

import java.io.IOException;
import java.net.ServerSocket;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.fdplatform.orchestrator.api.DepositController;
import com.fdplatform.orchestrator.testsupport.TestFixtures;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The bank process is simply not there: connections are refused outright.
 *
 * <p>This is the one failure mode where the outcome is genuinely <em>certain</em>
 * - no bytes reached the bank, so no deposit can exist. The customer is told so,
 * and a later retry with the same key creates the deposit for the first time.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class UnreachableBankIntegrationTest {

    private static final int DEAD_PORT = findClosedPort();

    @DynamicPropertySource
    static void pointAtNothing(DynamicPropertyRegistry registry) {
        registry.add("fdplatform.bank.base-url", () -> "http://127.0.0.1:" + DEAD_PORT);
        registry.add("fdplatform.bank.connect-timeout", () -> "500ms");
    }

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private CircuitBreaker bankCircuitBreaker;

    @LocalServerPort
    private int localPort;

    @BeforeEach
    void resetBreaker() {
        bankCircuitBreaker.reset();
    }

    /** Binds a port and immediately releases it, so nothing is listening there. */
    private static int findClosedPort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException ex) {
            throw new IllegalStateException("could not reserve a port", ex);
        }
    }

    private ResponseEntity<String> post(String idempotencyKey) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.add(DepositController.IDEMPOTENCY_KEY_HEADER, idempotencyKey);
        headers.add(DepositController.CLIENT_ID_HEADER, TestFixtures.CLIENT_ID);

        return restTemplate.exchange("http://127.0.0.1:" + localPort + "/v1/deposits", HttpMethod.POST,
                new HttpEntity<>(TestFixtures.requestJson(TestFixtures.NORMAL_AMOUNT), headers),
                String.class);
    }

    @Test
    @DisplayName("a refused connection is BANK_UNAVAILABLE, not PENDING")
    void refusedConnectionIsCertainFailure() {
        ResponseEntity<String> response = post("unreachable-it-0001");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response.getBody()).contains("\"code\":\"BANK_UNAVAILABLE\"");
        // The customer is explicitly told nothing was created, and that
        // retrying with the same key is safe.
        assertThat(response.getBody()).contains("was not created");
    }

    @Test
    @DisplayName("GET against a dead bank is a clean 503, not a 404")
    void getAgainstDeadBankIsNotFoundSafe() {
        ResponseEntity<String> response = restTemplate.getForEntity(
                "http://127.0.0.1:" + localPort + "/v1/deposits/FD0123456789abcdef01", String.class);

        // Saying "no such deposit" when we simply could not ask would be a lie.
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response.getBody()).doesNotContain("TRANSACTION_NOT_FOUND");
    }

    @Test
    @DisplayName("a dead bank trips the breaker after five attempts")
    void deadBankTripsTheBreaker() {
        for (int attempt = 1; attempt <= 5; attempt++) {
            assertThat(post("unreachable-it-1" + String.format("%03d", attempt)).getStatusCode())
                    .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        }

        assertThat(bankCircuitBreaker.getState()).isEqualTo(CircuitBreaker.State.OPEN);

        ResponseEntity<String> blocked = post("unreachable-it-2000");
        assertThat(blocked.getBody()).contains("\"code\":\"CIRCUIT_OPEN\"");
    }
}
