package com.fdplatform.orchestrator.e2e;

import java.math.BigDecimal;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;

import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.core5.util.Timeout;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.fdplatform.banksimulator.BankSimulatorApplication;
import com.fdplatform.orchestrator.api.DepositController;
import com.fdplatform.orchestrator.config.NeverRetryStrategy;
import com.fdplatform.orchestrator.service.TransactionReferenceGenerator;

/**
 * Boots the <strong>real, unmodified</strong> {@code fd-bank-simulator} on a
 * random port and drives the Deposit Service against it over real HTTP.
 *
 * <p>This is the suite that proves the acceptance criteria rather than a model
 * of them: the amounts 13, 500 and 999 behave specially because the actual bank
 * code says so, not because a stub was told to say so.
 *
 * <p>It lives in its own {@code e2eTest} source set so the bank simulator - and
 * the Spring Security and springdoc dependencies it drags in - never reach the
 * ordinary unit and integration test classpath.
 *
 * <p>Run it with {@code ./gradlew :fd-orchestrator-service:e2eTest}.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                // Spring Security arrives on this classpath with the bank
                // simulator. Left alone it would lock down the orchestrator's
                // own endpoints with a generated password.
                "spring.autoconfigure.exclude="
                        + "org.springframework.boot.autoconfigure.security.servlet.SecurityAutoConfiguration,"
                        + "org.springframework.boot.autoconfigure.security.servlet.SecurityFilterAutoConfiguration,"
                        + "org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration,"
                        // Actuator's management chain needs the HttpSecurity bean
                        // the exclusions above remove, so it has to go too.
                        + "org.springframework.boot.actuate.autoconfigure.security.servlet"
                        + ".ManagementWebSecurityAutoConfiguration"
        })
public abstract class AbstractRealBankE2ETest {

    private static ConfigurableApplicationContext bankContext;
    private static int bankPort;

    /**
     * Started lazily from {@link #bankProperties(DynamicPropertyRegistry)} because
     * that hook runs while the orchestrator's context is being built, which is
     * before any {@code @BeforeAll} method would get a chance to run.
     */
    private static synchronized void startRealBank() {
        if (bankContext != null) {
            return;
        }

        /*
         * These MUST be command line arguments, not builder .properties().
         *
         * .properties() registers *default* properties, the lowest precedence
         * source of all - lower than application.yaml. On this classpath the
         * orchestrator's application.yaml shadows the bank's, so a default
         * server.port=0 loses to "server.port: ${SERVER_PORT:8080}" and the
         * bank quietly boots on 8080. Command line args win over everything.
         */
        bankContext = new SpringApplicationBuilder(BankSimulatorApplication.class)
                .run(
                        "--server.port=0",
                        "--server.address=127.0.0.1",
                        "--spring.application.name=fd-bank-simulator-e2e",
                        "--spring.main.web-application-type=servlet",
                        "--management.endpoints.web.exposure.include=health");

        bankPort = ((ServletWebServerApplicationContext) bankContext).getWebServer().getPort();

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            if (bankContext != null) {
                bankContext.close();
            }
        }));
    }

    @DynamicPropertySource
    static void bankProperties(DynamicPropertyRegistry registry) {
        startRealBank();
        // 127.0.0.1, never "localhost": on machines where a proxy owns the IPv4
        // loopback the two are not interchangeable.
        registry.add("fdplatform.bank.base-url", () -> "http://127.0.0.1:" + bankPort);
    }

    protected static int bankPort() {
        return bankPort;
    }

    protected final TransactionReferenceGenerator referenceGenerator = new TransactionReferenceGenerator();

    @Autowired
    protected TestRestTemplate restTemplate;

    @Autowired
    protected CircuitBreaker bankCircuitBreaker;

    @LocalServerPort
    protected int localPort;

    @BeforeEach
    protected void prepare() {
        bankCircuitBreaker.reset();
        // Apache HttpClient's default strategy replays an HTTP 503, which would
        // run the orchestration twice and invalidate every "exactly once" count.
        restTemplate.getRestTemplate().setRequestFactory(nonRetryingRequestFactory());
    }

    private static ClientHttpRequestFactory nonRetryingRequestFactory() {
        CloseableHttpClient httpClient = HttpClients.custom()
                .disableAutomaticRetries()
                .setRetryStrategy(NeverRetryStrategy.INSTANCE)
                .setDefaultRequestConfig(RequestConfig.custom()
                        .setResponseTimeout(Timeout.ofSeconds(60))
                        .setConnectionRequestTimeout(Timeout.ofSeconds(60))
                        .build())
                .build();
        return new HttpComponentsClientHttpRequestFactory(httpClient);
    }

    // ------------------------------------------------------------------
    // Calling the Deposit Service
    // ------------------------------------------------------------------

    protected String baseUrl() {
        return "http://127.0.0.1:" + localPort;
    }

    protected String referenceFor(String idempotencyKey) {
        return referenceGenerator.generate(E2EFixtures.CLIENT_ID, idempotencyKey);
    }

    protected ResponseEntity<String> postDeposit(String idempotencyKey, BigDecimal amount) {
        return postDeposit(idempotencyKey, E2EFixtures.CLIENT_ID, E2EFixtures.requestJson(amount, 12));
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
    // Talking to the real bank directly, to confirm what it actually recorded
    // ------------------------------------------------------------------

    protected ResponseEntity<String> readBankDirectly(String transactionRef) {
        return restTemplate.getForEntity(
                "http://127.0.0.1:" + bankPort + "/fake-bank/transactions/" + transactionRef, String.class);
    }

    protected static String jsonField(String json, String field) {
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
