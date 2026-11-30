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
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Full stack over real HTTP: our controller, our RestClient, real sockets, with
 * the bank's behaviour - including its misbehaviour - driven by WireMock.
 */
class DepositHttpIntegrationTest extends AbstractBankIntegrationTest {

    // ==================================================================
    // Happy path and idempotency
    // ==================================================================

    @Test
    @DisplayName("a new deposit reads status first, then creates exactly once")
    void createsAfterStatusCheck() {
        String key = "http-it-success-01";
        String ref = referenceFor(key);

        stubStatusNotFound(ref);
        stubCreateSuccess(ref, "FD9000001234");

        ResponseEntity<String> response = postDeposit(key, TestFixtures.NORMAL_AMOUNT);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(response.getBody()).contains("\"status\":\"SUCCESS\"", "\"maskedFdAccountNumber\":\"****1234\"");

        verifyStatusCalled(ref, 1);
        verifyCreateCalled(1);
    }

    @Test
    @DisplayName("sends the derived reference and the raw account to the bank, and nothing else")
    void sendsExpectedPayloadToTheBank() {
        String key = "http-it-payload-1";
        String ref = referenceFor(key);

        stubStatusNotFound(ref);
        stubCreateSuccess(ref, "FD9000001234");

        postDeposit(key, TestFixtures.NORMAL_AMOUNT);

        BANK.verify(postRequestedFor(urlEqualTo(CREATE_PATH))
                .withRequestBody(matchingJsonPath("$.transactionRef", com.github.tomakehurst.wiremock.client.WireMock.equalTo(ref)))
                .withRequestBody(matchingJsonPath("$.sourceAccount", com.github.tomakehurst.wiremock.client.WireMock.equalTo(TestFixtures.SOURCE_ACCOUNT)))
                .withRequestBody(matchingJsonPath("$.tenureMonths", com.github.tomakehurst.wiremock.client.WireMock.equalTo("12"))));
    }

    @Test
    @DisplayName("an identical retry replays the result and creates nothing")
    void identicalRetryCreatesNothing() {
        String key = "http-it-replay-01";
        String ref = referenceFor(key);

        // First call: nothing recorded yet. Second call: the bank now knows.
        BANK.stubFor(get(urlEqualTo(STATUS_PATH + ref))
                .inScenario("replay").whenScenarioStateIs(Scenario.STARTED)
                .willReturn(jsonResponse(404, TestFixtures.bankErrorJson("NOT_FOUND")))
                .willSetStateTo("recorded"));
        BANK.stubFor(get(urlEqualTo(STATUS_PATH + ref))
                .inScenario("replay").whenScenarioStateIs("recorded")
                .willReturn(jsonResponse(200, TestFixtures.bankSuccessJson(ref, "FD9000001234"))));
        stubCreateSuccess(ref, "FD9000001234");

        ResponseEntity<String> first = postDeposit(key, TestFixtures.NORMAL_AMOUNT);
        ResponseEntity<String> second = postDeposit(key, TestFixtures.NORMAL_AMOUNT);

        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(second.getBody()).contains("\"transactionRef\":\"" + ref + "\"");
        assertThat(second.getBody()).contains("****1234");

        verifyCreateCalled(1);
    }

    @Test
    @DisplayName("a retry carrying a different body still returns the original result")
    void retryWithDifferentBodyReturnsOriginalResult() {
        String key = "http-it-drift-001";
        String ref = referenceFor(key);

        stubStatusSuccess(ref, "FD9000001234");

        // The idempotency key identifies the attempt, not the payload, so a
        // client that retries with a changed amount must not get a second FD.
        ResponseEntity<String> response = postDeposit(key, TestFixtures.CLIENT_ID,
                TestFixtures.requestJson(new java.math.BigDecimal("77777")));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).contains("\"status\":\"SUCCESS\"");
        verifyCreateCalled(0);
    }

    @Test
    @DisplayName("the same key used by two clients creates two separate deposits")
    void clientIdScopesTheIdempotencyKey() {
        String key = "http-it-shared-01";
        String refA = referenceGenerator.generate("retail-app", key);
        String refB = referenceGenerator.generate("partner-app", key);

        assertThat(refA).isNotEqualTo(refB);

        stubStatusNotFound(refA);
        stubStatusNotFound(refB);
        BANK.stubFor(post(urlEqualTo(CREATE_PATH))
                .withRequestBody(matchingJsonPath("$.transactionRef",
                        com.github.tomakehurst.wiremock.client.WireMock.equalTo(refA)))
                .willReturn(jsonResponse(200, TestFixtures.bankSuccessJson(refA, "FD9000001111"))));
        BANK.stubFor(post(urlEqualTo(CREATE_PATH))
                .withRequestBody(matchingJsonPath("$.transactionRef",
                        com.github.tomakehurst.wiremock.client.WireMock.equalTo(refB)))
                .willReturn(jsonResponse(200, TestFixtures.bankSuccessJson(refB, "FD9000002222"))));

        ResponseEntity<String> a = postDeposit(key, "retail-app",
                TestFixtures.requestJson(TestFixtures.NORMAL_AMOUNT));
        ResponseEntity<String> b = postDeposit(key, "partner-app",
                TestFixtures.requestJson(TestFixtures.NORMAL_AMOUNT));

        assertThat(a.getBody()).contains("****1111");
        assertThat(b.getBody()).contains("****2222");
        verifyCreateCalled(2);
    }

    // ==================================================================
    // Business failure
    // ==================================================================

    @Test
    @DisplayName("a business rejection is reported as FAILED with its reason")
    void businessRejectionIsReported() {
        String key = "http-it-rejected-1";
        String ref = referenceFor(key);

        stubStatusNotFound(ref);
        stubCreateBusinessFailure(ref);

        ResponseEntity<String> response = postDeposit(key, TestFixtures.BUSINESS_FAILURE_AMOUNT);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody())
                .contains("\"status\":\"FAILED\"", "\"failureReason\":\"INSUFFICIENT_FUNDS\"");
        assertThat(response.getBody()).doesNotContain("maskedFdAccountNumber");
    }

    @Test
    @DisplayName("a recorded failure is replayed, never retried into a success")
    void recordedFailureIsReplayed() {
        String key = "http-it-refailed-1";
        String ref = referenceFor(key);

        stubStatusFailed(ref);

        ResponseEntity<String> response = postDeposit(key, TestFixtures.BUSINESS_FAILURE_AMOUNT);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).contains("\"status\":\"FAILED\"");
        verifyCreateCalled(0);
    }

    // ==================================================================
    // Bank unavailable
    // ==================================================================

    @Test
    @DisplayName("HTTP 503 on create becomes BANK_UNAVAILABLE, and nothing is retried")
    void bankUnavailableOnCreate() {
        String key = "http-it-unavail-1";
        String ref = referenceFor(key);

        stubStatusNotFound(ref);
        stubCreateUnavailable();

        ResponseEntity<String> response = postDeposit(key, TestFixtures.BANK_DOWN_AMOUNT);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response.getBody()).contains("\"code\":\"BANK_UNAVAILABLE\"");
        verifyCreateCalled(1);
    }

    @Test
    @DisplayName("HTTP 503 on the status read never leads to a blind create")
    void bankUnavailableOnStatusRead() {
        String key = "http-it-statdown-1";
        String ref = referenceFor(key);

        BANK.stubFor(get(urlEqualTo(STATUS_PATH + ref))
                .willReturn(jsonResponse(503, TestFixtures.bankErrorJson("BANK_UNAVAILABLE"))));

        ResponseEntity<String> response = postDeposit(key, TestFixtures.NORMAL_AMOUNT);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        verifyCreateCalled(0);
        // A 503 is a deliberate answer, so the status read is not repeated.
        verifyStatusCalled(ref, 1);
    }

    @Test
    @DisplayName("a connection broken mid-read is a timeout, never a blind create")
    void brokenConnectionOnStatusReadDoesNotCreate() {
        String key = "http-it-refused-01";
        String ref = referenceFor(key);

        // The connection was established and then torn down, so the status is
        // genuinely unknown. What matters is that we do not guess and create.
        BANK.stubFor(get(urlEqualTo(STATUS_PATH + ref))
                .willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));

        ResponseEntity<String> response = postDeposit(key, TestFixtures.NORMAL_AMOUNT);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.GATEWAY_TIMEOUT);
        verifyCreateCalled(0);
    }

    // ==================================================================
    // Duplicate handling
    // ==================================================================

    @Test
    @DisplayName("HTTP 409 is resolved by reading the winner's record")
    void duplicateIsResolvedByStatusRead() {
        String key = "http-it-dup-00001";
        String ref = referenceFor(key);

        BANK.stubFor(get(urlEqualTo(STATUS_PATH + ref))
                .inScenario("dup").whenScenarioStateIs(Scenario.STARTED)
                .willReturn(jsonResponse(404, TestFixtures.bankErrorJson("NOT_FOUND")))
                .willSetStateTo("exists"));
        BANK.stubFor(get(urlEqualTo(STATUS_PATH + ref))
                .inScenario("dup").whenScenarioStateIs("exists")
                .willReturn(jsonResponse(200, TestFixtures.bankSuccessJson(ref, "FD9000005555"))));
        stubCreateDuplicate();

        ResponseEntity<String> response = postDeposit(key, TestFixtures.NORMAL_AMOUNT);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).contains("\"status\":\"SUCCESS\"", "****5555");

        // One create attempt only; the 409 is resolved by reading, never by
        // posting again.
        verifyCreateCalled(1);
        verifyStatusCalled(ref, 2);
    }

    @Test
    @DisplayName("a 409 whose record cannot be found is PENDING, never a second create")
    void unresolvableDuplicateIsPending() {
        String key = "http-it-dup-00002";
        String ref = referenceFor(key);

        stubStatusNotFound(ref);
        stubCreateDuplicate();

        ResponseEntity<String> response = postDeposit(key, TestFixtures.NORMAL_AMOUNT);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(response.getBody()).contains("\"status\":\"PENDING\"");
        verifyCreateCalled(1);
    }

    // ==================================================================
    // Malformed bank responses
    // ==================================================================

    @Test
    @DisplayName("garbage in the create response is PENDING, because the outcome is unknown")
    void malformedCreateResponseIsPending() {
        String key = "http-it-garbage-1";
        String ref = referenceFor(key);

        stubStatusNotFound(ref);
        BANK.stubFor(post(urlEqualTo(CREATE_PATH))
                .willReturn(jsonResponse(200, "{not json at all")));

        ResponseEntity<String> response = postDeposit(key, TestFixtures.NORMAL_AMOUNT);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(response.getBody()).contains("\"status\":\"PENDING\"");
        verifyCreateCalled(1);
    }

    @Test
    @DisplayName("an unknown status value in the create response is PENDING")
    void unknownStatusValueIsPending() {
        String key = "http-it-weird-001";
        String ref = referenceFor(key);

        stubStatusNotFound(ref);
        BANK.stubFor(post(urlEqualTo(CREATE_PATH)).willReturn(jsonResponse(200,
                "{\"transactionRef\":\"" + ref + "\",\"status\":\"MAYBE\",\"fdAccountNumber\":null}")));

        ResponseEntity<String> response = postDeposit(key, TestFixtures.NORMAL_AMOUNT);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(response.getBody()).contains("\"status\":\"PENDING\"");
    }

    @Test
    @DisplayName("an empty create response body is PENDING")
    void emptyCreateBodyIsPending() {
        String key = "http-it-empty-001";
        String ref = referenceFor(key);

        stubStatusNotFound(ref);
        BANK.stubFor(post(urlEqualTo(CREATE_PATH))
                .willReturn(aResponse().withStatus(200)
                        .withHeader("Content-Type", "application/json").withBody("")));

        ResponseEntity<String> response = postDeposit(key, TestFixtures.NORMAL_AMOUNT);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        verifyCreateCalled(1);
    }

    @Test
    @DisplayName("an unexpected HTTP status from create is PENDING, not a silent failure")
    void unexpectedCreateStatusIsPending() {
        String key = "http-it-500-00001";
        String ref = referenceFor(key);

        stubStatusNotFound(ref);
        BANK.stubFor(post(urlEqualTo(CREATE_PATH)).willReturn(aResponse().withStatus(500)));

        ResponseEntity<String> response = postDeposit(key, TestFixtures.NORMAL_AMOUNT);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        verifyCreateCalled(1);
    }

    @Test
    @DisplayName("a malformed status response on GET is a 502, not a false 404")
    void malformedStatusResponseOnGetIs502() {
        String ref = referenceFor("http-it-badstat-1");

        BANK.stubFor(get(urlEqualTo(STATUS_PATH + ref))
                .willReturn(jsonResponse(200, "{\"transactionRef\":\"" + ref + "\"}")));

        ResponseEntity<String> response = getDeposit(ref);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
        assertThat(response.getBody()).contains("\"code\":\"BANK_PROTOCOL_ERROR\"");
    }

    // ==================================================================
    // GET endpoint
    // ==================================================================

    @Test
    @DisplayName("GET reads straight from the bank and masks the FD account")
    void getReadsFromTheBank() {
        String ref = referenceFor("http-it-get-00001");
        stubStatusSuccess(ref, "FD9000007777");

        ResponseEntity<String> response = getDeposit(ref);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).contains("\"maskedFdAccountNumber\":\"****7777\"");
        assertThat(response.getBody()).doesNotContain("FD9000007777");
    }

    @Test
    @DisplayName("GET on an unknown reference is a 404")
    void getUnknownReferenceIs404() {
        String ref = referenceFor("http-it-get-00002");
        stubStatusNotFound(ref);

        ResponseEntity<String> response = getDeposit(ref);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(response.getBody()).contains("\"code\":\"TRANSACTION_NOT_FOUND\"");
    }

    @Test
    @DisplayName("the reference from POST can be fed straight back into GET")
    void postThenGetRoundTrip() {
        String key = "http-it-round-001";
        String ref = referenceFor(key);

        stubStatusNotFound(ref);
        stubCreateSuccess(ref, "FD9000008888");

        ResponseEntity<String> created = postDeposit(key, TestFixtures.NORMAL_AMOUNT);
        String returnedRef = created.getHeaders().getFirst("X-Transaction-Ref");

        assertThat(returnedRef).isEqualTo(ref);

        stubStatusSuccess(ref, "FD9000008888");
        ResponseEntity<String> fetched = getDeposit(returnedRef);

        assertThat(fetched.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(fetched.getBody()).contains("****8888");
    }
}
