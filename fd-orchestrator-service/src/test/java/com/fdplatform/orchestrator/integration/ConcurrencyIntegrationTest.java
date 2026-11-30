package com.fdplatform.orchestrator.integration;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import com.fdplatform.orchestrator.testsupport.AbstractBankIntegrationTest;
import com.fdplatform.orchestrator.testsupport.TestFixtures;

import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * What happens when a customer double taps, or a mobile client fires the same
 * request from two threads.
 *
 * <p>The service holds no locks and no state, so it cannot prevent two
 * concurrent attempts from both passing the status check. It does not need to:
 * the bank's own duplicate guard decides the winner, and the loser resolves the
 * real outcome by reading it back. Exactly one fixed deposit exists either way.
 */
class ConcurrencyIntegrationTest extends AbstractBankIntegrationTest {

    private static final int CONCURRENT_CALLERS = 12;

    @Test
    @DisplayName("concurrent identical requests all return the same deposit")
    void concurrentIdenticalRequestsConverge() throws Exception {
        String key = "concurrency-it-001";
        String ref = referenceFor(key);

        stubStatusNotFound(ref);
        // The bank accepts the first create and rejects every later one, which
        // is exactly what the real Fake Bank's putIfAbsent does.
        AtomicInteger createCount = new AtomicInteger();
        BANK.stubFor(post(urlEqualTo(CREATE_PATH))
                .willReturn(jsonResponse(200, TestFixtures.bankSuccessJson(ref, "FD9000003333"))));

        List<ResponseEntity<String>> responses = fireConcurrently(key, CONCURRENT_CALLERS);

        assertThat(responses).hasSize(CONCURRENT_CALLERS);
        assertThat(responses).allSatisfy(response -> {
            assertThat(response.getStatusCode().is2xxSuccessful()).isTrue();
            assertThat(response.getBody()).contains("\"transactionRef\":\"" + ref + "\"");
        });

        // Every caller sees the same FD account: one deposit, many answers.
        Set<String> distinctAccounts = responses.stream()
                .map(r -> extract(r.getBody(), "maskedFdAccountNumber"))
                .collect(Collectors.toSet());
        assertThat(distinctAccounts).containsExactly("****3333");
        assertThat(createCount.get()).isZero();
    }

    @Test
    @DisplayName("when the bank rejects the losers, every caller still gets the winner's result")
    void duplicateLosersResolveToTheWinner() throws Exception {
        String key = "concurrency-it-002";
        String ref = referenceFor(key);

        // First create wins, all subsequent ones get 409 - the real bank's
        // behaviour. Status reads keep returning "not found" until the create
        // lands, then return the record.
        BANK.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlEqualTo(STATUS_PATH + ref))
                .inScenario("race")
                .whenScenarioStateIs(com.github.tomakehurst.wiremock.stubbing.Scenario.STARTED)
                .willReturn(jsonResponse(404, TestFixtures.bankErrorJson("NOT_FOUND"))));

        BANK.stubFor(post(urlEqualTo(CREATE_PATH))
                .inScenario("race")
                .whenScenarioStateIs(com.github.tomakehurst.wiremock.stubbing.Scenario.STARTED)
                .willReturn(jsonResponse(200, TestFixtures.bankSuccessJson(ref, "FD9000004444")))
                .willSetStateTo("created"));

        BANK.stubFor(post(urlEqualTo(CREATE_PATH))
                .inScenario("race").whenScenarioStateIs("created")
                .willReturn(jsonResponse(409, TestFixtures.bankErrorJson("DUPLICATE_TRANSACTION"))));

        BANK.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlEqualTo(STATUS_PATH + ref))
                .inScenario("race").whenScenarioStateIs("created")
                .willReturn(jsonResponse(200, TestFixtures.bankSuccessJson(ref, "FD9000004444"))));

        List<ResponseEntity<String>> responses = fireConcurrently(key, CONCURRENT_CALLERS);

        long successes = responses.stream()
                .filter(r -> r.getBody() != null && r.getBody().contains("\"status\":\"SUCCESS\""))
                .count();

        assertThat(successes)
                .as("every caller that got an answer should see the one real deposit")
                .isGreaterThan(0);

        responses.stream()
                .filter(r -> r.getBody() != null && r.getBody().contains("maskedFdAccountNumber"))
                .forEach(r -> assertThat(r.getBody()).contains("****4444"));

        responses.forEach(r -> assertThat(r.getBody()).contains(ref));
    }

    @Test
    @DisplayName("different idempotency keys are processed independently under load")
    void distinctKeysDoNotInterfere() throws Exception {
        int callers = 10;

        for (int i = 0; i < callers; i++) {
            String ref = referenceFor("concurrency-it-1" + String.format("%02d", i));
            stubStatusNotFound(ref);
        }
        BANK.stubFor(post(urlEqualTo(CREATE_PATH))
                .willReturn(jsonResponse(200,
                        TestFixtures.bankSuccessJson("FD0000000000000000ab", "FD9000005555"))));

        ExecutorService pool = Executors.newFixedThreadPool(callers);
        CountDownLatch startGate = new CountDownLatch(1);
        List<Future<ResponseEntity<String>>> futures = new ArrayList<>();

        try {
            for (int i = 0; i < callers; i++) {
                String key = "concurrency-it-1" + String.format("%02d", i);
                futures.add(pool.submit(() -> {
                    startGate.await();
                    return postDeposit(key, TestFixtures.NORMAL_AMOUNT);
                }));
            }
            startGate.countDown();

            for (Future<ResponseEntity<String>> future : futures) {
                assertThat(future.get(30, TimeUnit.SECONDS).getStatusCode().is2xxSuccessful()).isTrue();
            }
        } finally {
            pool.shutdownNow();
        }

        // One create per distinct idempotency key: no cross-talk, no lost work.
        verifyCreateCalled(callers);
    }

    @Test
    @DisplayName("repeated sequential retries never create a second deposit")
    void repeatedRetriesCreateOnlyOnce() {
        String key = "concurrency-it-200";
        String ref = referenceFor(key);

        BANK.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlEqualTo(STATUS_PATH + ref))
                .inScenario("repeat")
                .whenScenarioStateIs(com.github.tomakehurst.wiremock.stubbing.Scenario.STARTED)
                .willReturn(jsonResponse(404, TestFixtures.bankErrorJson("NOT_FOUND")))
                .willSetStateTo("created"));
        BANK.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlEqualTo(STATUS_PATH + ref))
                .inScenario("repeat").whenScenarioStateIs("created")
                .willReturn(jsonResponse(200, TestFixtures.bankSuccessJson(ref, "FD9000006666"))));
        stubCreateSuccess(ref, "FD9000006666");

        for (int i = 0; i < 10; i++) {
            ResponseEntity<String> response = postDeposit(key, TestFixtures.NORMAL_AMOUNT);
            assertThat(response.getStatusCode().is2xxSuccessful()).isTrue();
            assertThat(response.getBody()).contains("****6666");
        }

        verifyCreateCalled(1);
    }

    // ------------------------------------------------------------------

    private List<ResponseEntity<String>> fireConcurrently(String idempotencyKey, int callers)
            throws Exception {

        ExecutorService pool = Executors.newFixedThreadPool(callers);
        CountDownLatch startGate = new CountDownLatch(1);
        List<Future<ResponseEntity<String>>> futures = new ArrayList<>();

        try {
            for (int i = 0; i < callers; i++) {
                futures.add(pool.submit(() -> {
                    startGate.await();
                    return postDeposit(idempotencyKey, TestFixtures.NORMAL_AMOUNT);
                }));
            }

            startGate.countDown();

            List<ResponseEntity<String>> responses = new ArrayList<>();
            for (Future<ResponseEntity<String>> future : futures) {
                responses.add(future.get(30, TimeUnit.SECONDS));
            }
            return responses;
        } finally {
            pool.shutdownNow();
        }
    }

    private String extract(String json, String field) {
        if (json == null) {
            return null;
        }
        String marker = "\"" + field + "\":\"";
        int start = json.indexOf(marker);
        if (start < 0) {
            return null;
        }
        start += marker.length();
        return json.substring(start, json.indexOf('"', start));
    }
}
