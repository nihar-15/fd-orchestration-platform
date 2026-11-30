package com.fdplatform.orchestrator.integration;

import com.github.tomakehurst.wiremock.http.Fault;
import com.github.tomakehurst.wiremock.stubbing.Scenario;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import com.fdplatform.orchestrator.testsupport.AbstractBankIntegrationTest;
import com.fdplatform.orchestrator.testsupport.TestFixtures;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * The asymmetry at the heart of the retry policy: a status read is safe and may
 * be repeated once, a create is unsafe and is never repeated by anyone - not by
 * the service, and not by the HTTP client underneath it.
 */
class BankRetryPolicyIntegrationTest extends AbstractBankIntegrationTest {

    // ==================================================================
    // Status reads: at most one retry
    // ==================================================================

    @Test
    @DisplayName("a dropped connection on a status read is retried once and then succeeds")
    void statusReadIsRetriedOnceOnConnectionFailure() {
        String ref = referenceFor("retry-it-00000001");

        BANK.stubFor(get(urlEqualTo(STATUS_PATH + ref))
                .inScenario("flaky").whenScenarioStateIs(Scenario.STARTED)
                .willReturn(aResponse().withFault(Fault.EMPTY_RESPONSE))
                .willSetStateTo("healthy"));
        BANK.stubFor(get(urlEqualTo(STATUS_PATH + ref))
                .inScenario("flaky").whenScenarioStateIs("healthy")
                .willReturn(jsonResponse(200, TestFixtures.bankSuccessJson(ref, "FD9000004444"))));

        ResponseEntity<String> response = getDeposit(ref);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).contains("****4444");
        verifyStatusCalled(ref, 2);
    }

    @Test
    @DisplayName("a status read is retried at most once, never in a loop")
    void statusReadIsRetriedAtMostOnce() {
        String ref = referenceFor("retry-it-00000002");

        BANK.stubFor(get(urlEqualTo(STATUS_PATH + ref))
                .willReturn(aResponse().withFault(Fault.EMPTY_RESPONSE)));

        ResponseEntity<String> response = getDeposit(ref);

        assertThat(response.getStatusCode().is5xxServerError()).isTrue();
        // One original attempt plus exactly one retry.
        verifyStatusCalled(ref, 2);
    }

    @Test
    @DisplayName("an HTTP 503 on a status read is not retried at all")
    void httpAnswersAreNotRetried() {
        String ref = referenceFor("retry-it-00000003");

        BANK.stubFor(get(urlEqualTo(STATUS_PATH + ref))
                .willReturn(jsonResponse(503, TestFixtures.bankErrorJson("BANK_UNAVAILABLE"))));

        ResponseEntity<String> response = getDeposit(ref);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        // The bank gave a deliberate answer. Repeating it would just add load.
        verifyStatusCalled(ref, 1);
    }

    @Test
    @DisplayName("a 404 is not retried; it is a normal answer")
    void notFoundIsNotRetried() {
        String ref = referenceFor("retry-it-00000004");
        stubStatusNotFound(ref);

        getDeposit(ref);

        verifyStatusCalled(ref, 1);
    }

    @Test
    @DisplayName("the status read retry also applies on the create path")
    void statusReadRetryAppliesBeforeCreate() {
        String key = "retry-it-00000005";
        String ref = referenceFor(key);

        BANK.stubFor(get(urlEqualTo(STATUS_PATH + ref))
                .inScenario("pre-create").whenScenarioStateIs(Scenario.STARTED)
                .willReturn(aResponse().withFault(Fault.EMPTY_RESPONSE))
                .willSetStateTo("healthy"));
        BANK.stubFor(get(urlEqualTo(STATUS_PATH + ref))
                .inScenario("pre-create").whenScenarioStateIs("healthy")
                .willReturn(jsonResponse(404, TestFixtures.bankErrorJson("NOT_FOUND"))));
        stubCreateSuccess(ref, "FD9000006666");

        ResponseEntity<String> response = postDeposit(key, TestFixtures.NORMAL_AMOUNT);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        verifyStatusCalled(ref, 2);
        verifyCreateCalled(1);
    }

    // ==================================================================
    // Creates: never repeated
    // ==================================================================

    @Test
    @DisplayName("a dropped connection during create is never retried")
    void createIsNeverRetriedOnConnectionFailure() {
        String key = "retry-it-00000006";
        String ref = referenceFor(key);

        stubStatusNotFound(ref);
        BANK.stubFor(post(urlEqualTo(CREATE_PATH))
                .willReturn(aResponse().withFault(Fault.EMPTY_RESPONSE)));

        ResponseEntity<String> response = postDeposit(key, TestFixtures.NORMAL_AMOUNT);

        // The connection broke after the request went out, so the bank may have
        // created the deposit. PENDING is the only safe answer.
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        verifyCreateCalled(1);
    }

    @Test
    @DisplayName("a reset connection during create is never retried")
    void createIsNeverRetriedOnReset() {
        String key = "retry-it-00000007";
        String ref = referenceFor(key);

        stubStatusNotFound(ref);
        BANK.stubFor(post(urlEqualTo(CREATE_PATH))
                .willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));

        postDeposit(key, TestFixtures.NORMAL_AMOUNT);

        verifyCreateCalled(1);
    }

    @Test
    @DisplayName("a malformed chunk during create is never retried")
    void createIsNeverRetriedOnMalformedResponse() {
        String key = "retry-it-00000008";
        String ref = referenceFor(key);

        stubStatusNotFound(ref);
        BANK.stubFor(post(urlEqualTo(CREATE_PATH))
                .willReturn(aResponse().withFault(Fault.MALFORMED_RESPONSE_CHUNK)));

        postDeposit(key, TestFixtures.NORMAL_AMOUNT);

        verifyCreateCalled(1);
    }

    @Test
    @DisplayName("a 503 on create is never retried")
    void createIsNeverRetriedOn503() {
        String key = "retry-it-00000009";
        String ref = referenceFor(key);

        stubStatusNotFound(ref);
        stubCreateUnavailable();

        ResponseEntity<String> response = postDeposit(key, TestFixtures.BANK_DOWN_AMOUNT);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        verifyCreateCalled(1);
    }
}
