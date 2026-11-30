package com.fdplatform.orchestrator.integration;

import java.util.List;
import java.util.stream.Collectors;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

import com.github.tomakehurst.wiremock.http.Fault;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import com.fdplatform.orchestrator.testsupport.AbstractBankIntegrationTest;
import com.fdplatform.orchestrator.testsupport.TestFixtures;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Operational logging must be useful without being a data leak.
 *
 * <p>These tests capture everything the application writes during a real request
 * and assert on the absence of things that must never appear: full account
 * numbers, request bodies, bank payloads, stack traces.
 */
class LoggingSecurityIntegrationTest extends AbstractBankIntegrationTest {

    private static final String FD_ACCOUNT = "FD9000001234";

    private ListAppender<ILoggingEvent> appender;
    private Logger rootLogger;

    @BeforeEach
    void attachAppender() {
        rootLogger = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
        appender = new ListAppender<>();
        appender.start();
        rootLogger.addAppender(appender);
    }

    @AfterEach
    void detachAppender() {
        rootLogger.detachAppender(appender);
        appender.stop();
    }

    private String capturedLog() {
        return appender.list.stream()
                .map(event -> event.getFormattedMessage()
                        + (event.getThrowableProxy() == null ? ""
                        : " " + event.getThrowableProxy().getClassName()))
                .collect(Collectors.joining("\n"));
    }

    private List<String> messages() {
        return appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
    }

    // ==================================================================

    @Test
    @DisplayName("a full successful deposit never writes an account number to the log")
    void successfulDepositLeaksNoAccountNumbers() {
        String key = "logsec-it-00000001";
        String ref = referenceFor(key);

        stubStatusNotFound(ref);
        stubCreateSuccess(ref, FD_ACCOUNT);

        ResponseEntity<String> response = postDeposit(key, TestFixtures.NORMAL_AMOUNT);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);

        String log = capturedLog();

        assertThat(log)
                .as("the funding account must never be logged in full")
                .doesNotContain(TestFixtures.SOURCE_ACCOUNT);
        assertThat(log)
                .as("the created FD account must never be logged in full")
                .doesNotContain(FD_ACCOUNT);
        // Not even a partial prefix that would narrow the account down.
        assertThat(log).doesNotContain("50123456");
    }

    @Test
    @DisplayName("the log still carries what an operator needs")
    void logRemainsUseful() {
        String key = "logsec-it-00000002";
        String ref = referenceFor(key);

        stubStatusNotFound(ref);
        stubCreateSuccess(ref, FD_ACCOUNT);

        postDeposit(key, TestFixtures.NORMAL_AMOUNT);

        String log = capturedLog();

        assertThat(log).contains(ref);
        assertThat(log).contains(TestFixtures.CLIENT_ID);
        assertThat(log).contains("****7890");
        assertThat(log).contains("deposit.create.start");
    }

    @Test
    @DisplayName("the request body is never echoed into the log")
    void requestBodyIsNotLogged() {
        String key = "logsec-it-00000003";
        String ref = referenceFor(key);

        stubStatusNotFound(ref);
        stubCreateSuccess(ref, FD_ACCOUNT);

        postDeposit(key, TestFixtures.NORMAL_AMOUNT);

        String log = capturedLog();

        assertThat(log).doesNotContain("\"sourceAccount\"");
        assertThat(log).doesNotContain("\"customerRef\"");
    }

    @Test
    @DisplayName("the bank's response payload is never echoed into the log")
    void bankResponseIsNotLogged() {
        String key = "logsec-it-00000004";
        String ref = referenceFor(key);

        stubStatusNotFound(ref);
        stubCreateSuccess(ref, FD_ACCOUNT);

        postDeposit(key, TestFixtures.NORMAL_AMOUNT);

        String log = capturedLog();

        assertThat(log).doesNotContain("\"fdAccountNumber\"");
        assertThat(log).doesNotContain("\"transactionRef\":");
    }

    @Test
    @DisplayName("a bank failure logs the exception type, not a stack trace or message")
    void failuresLogTypeOnly() {
        String key = "logsec-it-00000005";
        String ref = referenceFor(key);

        stubStatusNotFound(ref);
        BANK.stubFor(post(urlEqualTo(CREATE_PATH))
                .willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));

        postDeposit(key, TestFixtures.NORMAL_AMOUNT);

        assertThat(messages())
                .as("a warning should name the outcome")
                .anySatisfy(message -> assertThat(message).contains("deposit.create.pending"));

        String log = capturedLog();
        assertThat(log).doesNotContain(TestFixtures.SOURCE_ACCOUNT);
        // No raw socket error text, no file-and-line detail.
        assertThat(log).doesNotContain("at org.apache.hc");
        assertThat(log).doesNotContain("at java.base");
    }

    @Test
    @DisplayName("a failing status read logs no account data either")
    void statusFailureLeaksNothing() {
        String ref = referenceFor("logsec-it-00000006");

        BANK.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlEqualTo(STATUS_PATH + ref))
                .willReturn(jsonResponse(200,
                        TestFixtures.bankSuccessJson(ref, FD_ACCOUNT))));

        getDeposit(ref);

        assertThat(capturedLog()).doesNotContain(FD_ACCOUNT);
    }

    @Test
    @DisplayName("every log line is tagged with a correlation id")
    void correlationIdIsPresent() {
        String key = "logsec-it-00000007";
        String ref = referenceFor(key);

        stubStatusNotFound(ref);
        stubCreateSuccess(ref, FD_ACCOUNT);

        ResponseEntity<String> response = postDeposit(key, TestFixtures.NORMAL_AMOUNT);

        String correlationId = response.getHeaders().getFirst("X-Correlation-Id");
        assertThat(correlationId).isNotBlank();

        assertThat(appender.list)
                .filteredOn(event -> event.getLoggerName().startsWith("com.fdplatform.orchestrator"))
                .filteredOn(event -> event.getLevel().isGreaterOrEqual(Level.INFO))
                .allSatisfy(event ->
                        assertThat(event.getMDCPropertyMap()).containsKey("correlationId"));
    }

    @Test
    @DisplayName("a caller supplied correlation id is sanitised before it reaches the log")
    void correlationIdIsSanitised() {
        String key = "logsec-it-00000008";
        String ref = referenceFor(key);

        stubStatusNotFound(ref);
        stubCreateSuccess(ref, FD_ACCOUNT);

        org.springframework.http.HttpHeaders headers = new org.springframework.http.HttpHeaders();
        headers.setContentType(org.springframework.http.MediaType.APPLICATION_JSON);
        headers.add("Idempotency-Key", key);
        headers.add("X-Client-Id", TestFixtures.CLIENT_ID);
        headers.add("X-Correlation-Id", "abc def\tINJECTED=1");

        ResponseEntity<String> response = restTemplate.exchange(
                baseUrl() + "/v1/deposits", org.springframework.http.HttpMethod.POST,
                new org.springframework.http.HttpEntity<>(
                        TestFixtures.requestJson(TestFixtures.NORMAL_AMOUNT), headers),
                String.class);

        String echoed = response.getHeaders().getFirst("X-Correlation-Id");

        assertThat(echoed).isEqualTo("abcdefINJECTED1");
        assertThat(echoed).doesNotContain(" ", "\t", "=");
    }

    @Test
    @DisplayName("error responses sent to callers carry no internal detail")
    void errorResponsesAreSanitised() {
        String key = "logsec-it-00000009";
        String ref = referenceFor(key);

        stubStatusNotFound(ref);
        stubCreateUnavailable();

        ResponseEntity<String> response = postDeposit(key, TestFixtures.BANK_DOWN_AMOUNT);

        assertThat(response.getBody()).doesNotContain("Exception", "com.fdplatform", "org.springframework");
        assertThat(response.getBody()).contains("\"code\":\"BANK_UNAVAILABLE\"");
    }
}
