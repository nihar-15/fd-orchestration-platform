package com.fdplatform.orchestrator.testsupport;

import java.math.BigDecimal;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.WireMock;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;

import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.core5.util.Timeout;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.fdplatform.orchestrator.api.DepositController;
import com.fdplatform.orchestrator.config.NeverRetryStrategy;
import com.fdplatform.orchestrator.service.TransactionReferenceGenerator;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;

/**
 * Base for tests that exercise the full Spring stack over real sockets, with
 * WireMock standing in for the Fake Bank.
 *
 * <p>WireMock is used rather than the real bank here because these tests need
 * failure modes the real bank cannot produce on demand: a dropped connection, a
 * half written body, an HTTP 500. The real bank gets its own end-to-end suite in
 * the {@code e2eTest} source set.
 *
 * <p>Everything binds to {@code 127.0.0.1} explicitly. Relying on "localhost"
 * resolution is a well known source of flaky integration tests on machines where
 * IPv4 and IPv6 loopback are not interchangeable.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
public abstract class AbstractBankIntegrationTest {

    protected static final WireMockServer BANK;

    static {
        BANK = new WireMockServer(WireMockConfiguration.options()
                .bindAddress("127.0.0.1")
                .dynamicPort());
        BANK.start();
        Runtime.getRuntime().addShutdownHook(new Thread(BANK::stop));
    }

    @DynamicPropertySource
    static void bankProperties(DynamicPropertyRegistry registry) {
        registry.add("fdplatform.bank.base-url", () -> "http://127.0.0.1:" + BANK.port());
    }

    protected static final String STATUS_PATH = "/fake-bank/transactions/";
    protected static final String CREATE_PATH = "/fake-bank/fd";

    protected final TransactionReferenceGenerator referenceGenerator = new TransactionReferenceGenerator();

    @Autowired
    protected TestRestTemplate restTemplate;

    @Autowired
    protected CircuitBreaker bankCircuitBreaker;

    @LocalServerPort
    protected int localPort;

    /**
     * Must stay {@code protected}: a package-private lifecycle method declared
     * in another package is not inherited, and the silent result is tests that
     * see the previous test's request journal and breaker state.
     */
    @BeforeEach
    protected void resetBetweenTests() {
        BANK.resetAll();
        // Without this, a breaker tripped by one test would reject the next one.
        bankCircuitBreaker.reset();

        // TestRestTemplate auto-detects Apache HttpClient 5, whose default
        // strategy replays a request after an HTTP 503. That would silently run
        // the orchestration twice and make every "called exactly once" assertion
        // in this suite meaningless, so the test client is pinned to no retries.
        restTemplate.getRestTemplate().setRequestFactory(nonRetryingRequestFactory());
    }

    private static ClientHttpRequestFactory nonRetryingRequestFactory() {
        CloseableHttpClient httpClient = HttpClients.custom()
                .disableAutomaticRetries()
                .setRetryStrategy(NeverRetryStrategy.INSTANCE)
                .setDefaultRequestConfig(RequestConfig.custom()
                        // Generous: several tests deliberately make the bank slow,
                        // and this timeout must never be the thing that fires.
                        .setResponseTimeout(Timeout.ofSeconds(30))
                        .setConnectionRequestTimeout(Timeout.ofSeconds(30))
                        .build())
                .build();

        return new HttpComponentsClientHttpRequestFactory(httpClient);
    }

    // ------------------------------------------------------------------
    // Calling our own service
    // ------------------------------------------------------------------

    protected String baseUrl() {
        return "http://127.0.0.1:" + localPort;
    }

    protected String referenceFor(String idempotencyKey) {
        return referenceGenerator.generate(TestFixtures.CLIENT_ID, idempotencyKey);
    }

    protected ResponseEntity<String> postDeposit(String idempotencyKey, BigDecimal amount) {
        return postDeposit(idempotencyKey, TestFixtures.CLIENT_ID, TestFixtures.requestJson(amount));
    }

    protected ResponseEntity<String> postDeposit(String idempotencyKey, String clientId, String jsonBody) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (idempotencyKey != null) {
            headers.add(DepositController.IDEMPOTENCY_KEY_HEADER, idempotencyKey);
        }
        if (clientId != null) {
            headers.add(DepositController.CLIENT_ID_HEADER, clientId);
        }

        return restTemplate.exchange(baseUrl() + "/v1/deposits", HttpMethod.POST,
                new HttpEntity<>(jsonBody, headers), String.class);
    }

    protected ResponseEntity<String> getDeposit(String transactionRef) {
        return restTemplate.getForEntity(baseUrl() + "/v1/deposits/" + transactionRef, String.class);
    }

    // ------------------------------------------------------------------
    // Bank stubs
    // ------------------------------------------------------------------

    protected void stubStatusNotFound(String transactionRef) {
        BANK.stubFor(get(urlEqualTo(STATUS_PATH + transactionRef))
                .willReturn(jsonResponse(404, TestFixtures.bankErrorJson("NOT_FOUND"))));
    }

    protected void stubStatusSuccess(String transactionRef, String fdAccountNumber) {
        BANK.stubFor(get(urlEqualTo(STATUS_PATH + transactionRef))
                .willReturn(jsonResponse(200, TestFixtures.bankSuccessJson(transactionRef, fdAccountNumber))));
    }

    protected void stubStatusFailed(String transactionRef) {
        BANK.stubFor(get(urlEqualTo(STATUS_PATH + transactionRef))
                .willReturn(jsonResponse(200, TestFixtures.bankFailureJson(transactionRef))));
    }

    protected void stubCreateSuccess(String transactionRef, String fdAccountNumber) {
        BANK.stubFor(post(urlEqualTo(CREATE_PATH))
                .willReturn(jsonResponse(200, TestFixtures.bankSuccessJson(transactionRef, fdAccountNumber))));
    }

    protected void stubCreateBusinessFailure(String transactionRef) {
        BANK.stubFor(post(urlEqualTo(CREATE_PATH))
                .willReturn(jsonResponse(200, TestFixtures.bankFailureJson(transactionRef))));
    }

    protected void stubCreateUnavailable() {
        BANK.stubFor(post(urlEqualTo(CREATE_PATH))
                .willReturn(jsonResponse(503, TestFixtures.bankErrorJson("BANK_UNAVAILABLE"))));
    }

    protected void stubCreateDuplicate() {
        BANK.stubFor(post(urlEqualTo(CREATE_PATH))
                .willReturn(jsonResponse(409, TestFixtures.bankErrorJson("DUPLICATE_TRANSACTION"))));
    }

    protected static com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder jsonResponse(
            int status, String body) {
        return aResponse()
                .withStatus(status)
                .withHeader("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                .withBody(body);
    }

    // ------------------------------------------------------------------
    // Bank call assertions
    // ------------------------------------------------------------------

    protected void verifyCreateCalled(int times) {
        BANK.verify(times, WireMock.postRequestedFor(urlEqualTo(CREATE_PATH)));
    }

    protected void verifyStatusCalled(String transactionRef, int times) {
        BANK.verify(times, WireMock.getRequestedFor(urlEqualTo(STATUS_PATH + transactionRef)));
    }
}
