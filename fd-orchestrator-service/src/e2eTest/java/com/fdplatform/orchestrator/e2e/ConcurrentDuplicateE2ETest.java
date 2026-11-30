package com.fdplatform.orchestrator.e2e;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The double tap: many identical requests arriving at once.
 *
 * <p>The Deposit Service is stateless and takes no locks, so several callers can
 * and will pass the status check together. Correctness comes from the bank's own
 * duplicate guard plus the deterministic reference, not from coordination in
 * this service. These tests assert the outcome that actually matters: one fixed
 * deposit, and every caller told about that same one.
 */
class ConcurrentDuplicateE2ETest extends AbstractRealBankE2ETest {

    private static final int CALLERS = 16;

    @Test
    @DisplayName("sixteen simultaneous identical requests create exactly one fixed deposit")
    void concurrentIdenticalRequestsCreateOneDeposit() throws Exception {
        String key = "e2e-concurrent-0001";
        String ref = referenceFor(key);

        List<ResponseEntity<String>> responses = fireTogether(key, CALLERS);

        assertThat(responses).hasSize(CALLERS);

        // Everyone succeeded, and everyone is talking about the same reference.
        assertThat(responses).allSatisfy(response -> {
            assertThat(response.getStatusCode().is2xxSuccessful())
                    .as("unexpected status %s with body %s", response.getStatusCode(), response.getBody())
                    .isTrue();
            assertThat(jsonField(response.getBody(), "transactionRef")).isEqualTo(ref);
        });

        // Exactly one caller created it; the rest replayed it.
        long created = responses.stream()
                .filter(r -> r.getStatusCode() == HttpStatus.CREATED)
                .count();
        assertThat(created)
                .as("exactly one caller should have been the creator")
                .isEqualTo(1);

        // The decisive assertion: one FD account number, shared by all answers.
        Set<String> accounts = responses.stream()
                .map(r -> jsonField(r.getBody(), "maskedFdAccountNumber"))
                .collect(Collectors.toSet());
        assertThat(accounts).hasSize(1);

        // And the bank agrees.
        ResponseEntity<String> atBank = readBankDirectly(ref);
        assertThat(atBank.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(jsonField(atBank.getBody(), "fdAccountNumber"))
                .endsWith(accounts.iterator().next().substring(4));
    }

    @Test
    @DisplayName("a concurrent burst followed by sequential retries still yields one deposit")
    void burstThenRetriesStillOneDeposit() throws Exception {
        String key = "e2e-concurrent-0002";
        String ref = referenceFor(key);

        List<ResponseEntity<String>> burst = fireTogether(key, 8);
        String account = jsonField(burst.get(0).getBody(), "maskedFdAccountNumber");

        for (int i = 0; i < 5; i++) {
            ResponseEntity<String> retry = postDeposit(key, E2EFixtures.NORMAL);

            assertThat(retry.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(jsonField(retry.getBody(), "maskedFdAccountNumber")).isEqualTo(account);
        }

        assertThat(jsonField(readBankDirectly(ref).getBody(), "fdAccountNumber"))
                .endsWith(account.substring(4));
    }

    @Test
    @DisplayName("distinct idempotency keys under load each get their own deposit")
    void distinctKeysEachGetTheirOwnDeposit() throws Exception {
        int callers = 12;
        ExecutorService pool = Executors.newFixedThreadPool(callers);
        CountDownLatch gate = new CountDownLatch(1);
        List<Future<ResponseEntity<String>>> futures = new ArrayList<>();

        try {
            for (int i = 0; i < callers; i++) {
                String key = "e2e-distinct-" + String.format("%04d", i);
                futures.add(pool.submit(() -> {
                    gate.await();
                    return postDeposit(key, E2EFixtures.NORMAL);
                }));
            }
            gate.countDown();

            Set<String> accounts = new java.util.HashSet<>();
            for (Future<ResponseEntity<String>> future : futures) {
                ResponseEntity<String> response = future.get(60, TimeUnit.SECONDS);

                assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
                accounts.add(jsonField(response.getBody(), "maskedFdAccountNumber"));
            }

            // Twelve different keys, twelve different fixed deposits.
            assertThat(accounts).hasSize(callers);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("concurrent requests for a business failure also converge on one record")
    void concurrentBusinessFailuresConverge() throws Exception {
        String key = "e2e-concurrent-0003";
        String ref = referenceFor(key);

        ExecutorService pool = Executors.newFixedThreadPool(8);
        CountDownLatch gate = new CountDownLatch(1);
        List<Future<ResponseEntity<String>>> futures = new ArrayList<>();

        try {
            for (int i = 0; i < 8; i++) {
                futures.add(pool.submit(() -> {
                    gate.await();
                    return postDeposit(key, E2EFixtures.BUSINESS_FAILURE);
                }));
            }
            gate.countDown();

            for (Future<ResponseEntity<String>> future : futures) {
                ResponseEntity<String> response = future.get(60, TimeUnit.SECONDS);

                assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
                assertThat(response.getBody()).contains("\"status\":\"FAILED\"");
                assertThat(jsonField(response.getBody(), "transactionRef")).isEqualTo(ref);
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(readBankDirectly(ref).getBody()).contains("\"status\":\"FAILED\"");
    }

    // ------------------------------------------------------------------

    private List<ResponseEntity<String>> fireTogether(String idempotencyKey, int callers) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(callers);
        CountDownLatch gate = new CountDownLatch(1);
        List<Future<ResponseEntity<String>>> futures = new ArrayList<>();

        try {
            for (int i = 0; i < callers; i++) {
                futures.add(pool.submit(() -> {
                    gate.await();
                    return postDeposit(idempotencyKey, E2EFixtures.NORMAL);
                }));
            }
            gate.countDown();

            List<ResponseEntity<String>> responses = new ArrayList<>();
            for (Future<ResponseEntity<String>> future : futures) {
                responses.add(future.get(60, TimeUnit.SECONDS));
            }
            return responses;
        } finally {
            pool.shutdownNow();
        }
    }
}
