package com.fdplatform.orchestrator.api;

import java.math.BigDecimal;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.fdplatform.orchestrator.api.dto.DepositResponse;
import com.fdplatform.orchestrator.api.dto.DepositStatus;
import com.fdplatform.orchestrator.bank.BankOperation;
import com.fdplatform.orchestrator.bank.exception.BankProtocolException;
import com.fdplatform.orchestrator.bank.exception.BankTimeoutException;
import com.fdplatform.orchestrator.bank.exception.BankUnavailableException;
import com.fdplatform.orchestrator.service.DepositOutcome;
import com.fdplatform.orchestrator.service.DepositService;
import com.fdplatform.orchestrator.service.exception.DepositNotFoundException;
import com.fdplatform.orchestrator.testsupport.TestFixtures;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The HTTP contract: status codes, headers, validation and error shapes. */
@WebMvcTest(DepositController.class)
class DepositControllerTest {

    private static final String REF = "FD6e37f91a3eb73bd192";
    private static final String KEY = "controller-key-001";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private DepositService depositService;

    private static DepositResponse success() {
        return new DepositResponse(REF, DepositStatus.SUCCESS, "****7890", "****1234",
                TestFixtures.NORMAL_AMOUNT, 12, null, "Fixed deposit created successfully.");
    }

    // ------------------------------------------------------------------
    // Status code mapping
    // ------------------------------------------------------------------

    @Test
    @DisplayName("a freshly created deposit is 201 with a Location header")
    void freshCreateIs201() throws Exception {
        when(depositService.createDeposit(any())).thenReturn(DepositOutcome.created(success()));

        mockMvc.perform(post("/v1/deposits")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(DepositController.IDEMPOTENCY_KEY_HEADER, KEY)
                        .header(DepositController.CLIENT_ID_HEADER, TestFixtures.CLIENT_ID)
                        .content(TestFixtures.requestJson(TestFixtures.NORMAL_AMOUNT)))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "/v1/deposits/" + REF))
                .andExpect(header().string(DepositController.TRANSACTION_REF_HEADER, REF))
                .andExpect(jsonPath("$.status").value("SUCCESS"))
                .andExpect(jsonPath("$.transactionRef").value(REF))
                .andExpect(jsonPath("$.maskedSourceAccount").value("****7890"))
                .andExpect(jsonPath("$.maskedFdAccountNumber").value("****1234"));
    }

    @Test
    @DisplayName("a replayed deposit is 200, so callers can tell a retry apart")
    void replayIs200() throws Exception {
        when(depositService.createDeposit(any())).thenReturn(DepositOutcome.replayed(success()));

        mockMvc.perform(post("/v1/deposits")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(DepositController.IDEMPOTENCY_KEY_HEADER, KEY)
                        .header(DepositController.CLIENT_ID_HEADER, TestFixtures.CLIENT_ID)
                        .content(TestFixtures.requestJson(TestFixtures.NORMAL_AMOUNT)))
                .andExpect(status().isOk())
                .andExpect(header().doesNotExist("Location"))
                .andExpect(jsonPath("$.status").value("SUCCESS"));
    }

    @Test
    @DisplayName("a business rejection is 200 with status FAILED, not an error body")
    void businessFailureIs200() throws Exception {
        when(depositService.createDeposit(any())).thenReturn(DepositOutcome.created(
                new DepositResponse(REF, DepositStatus.FAILED, "****7890", null,
                        TestFixtures.BUSINESS_FAILURE_AMOUNT, 12, "INSUFFICIENT_FUNDS",
                        "The bank rejected this deposit.")));

        mockMvc.perform(post("/v1/deposits")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(DepositController.IDEMPOTENCY_KEY_HEADER, KEY)
                        .header(DepositController.CLIENT_ID_HEADER, TestFixtures.CLIENT_ID)
                        .content(TestFixtures.requestJson(TestFixtures.BUSINESS_FAILURE_AMOUNT)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.failureReason").value("INSUFFICIENT_FUNDS"))
                .andExpect(jsonPath("$.maskedFdAccountNumber").doesNotExist());
    }

    @Test
    @DisplayName("an unconfirmed deposit is 202 PENDING")
    void pendingIs202() throws Exception {
        when(depositService.createDeposit(any())).thenReturn(DepositOutcome.created(
                new DepositResponse(REF, DepositStatus.PENDING, "****7890", null,
                        TestFixtures.SLOW_BANK_AMOUNT, 12, null, "not confirmed yet")));

        mockMvc.perform(post("/v1/deposits")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(DepositController.IDEMPOTENCY_KEY_HEADER, KEY)
                        .header(DepositController.CLIENT_ID_HEADER, TestFixtures.CLIENT_ID)
                        .content(TestFixtures.requestJson(TestFixtures.SLOW_BANK_AMOUNT)))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.transactionRef").value(REF));
    }

    @Test
    @DisplayName("passes both headers through to the service")
    void forwardsHeadersToTheService() throws Exception {
        when(depositService.createDeposit(any())).thenReturn(DepositOutcome.created(success()));

        mockMvc.perform(post("/v1/deposits")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(DepositController.IDEMPOTENCY_KEY_HEADER, KEY)
                        .header(DepositController.CLIENT_ID_HEADER, "partner-app")
                        .content(TestFixtures.requestJson(TestFixtures.NORMAL_AMOUNT)))
                .andExpect(status().isCreated());

        verify(depositService).createDeposit(org.mockito.ArgumentMatchers.argThat(command ->
                command.clientId().equals("partner-app")
                        && command.idempotencyKey().equals(KEY)));
    }

    // ------------------------------------------------------------------
    // Mandatory headers
    // ------------------------------------------------------------------

    @Test
    @DisplayName("a missing Idempotency-Key is rejected before the bank is touched")
    void missingIdempotencyKeyIsRejected() throws Exception {
        mockMvc.perform(post("/v1/deposits")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(DepositController.CLIENT_ID_HEADER, TestFixtures.CLIENT_ID)
                        .content(TestFixtures.requestJson(TestFixtures.NORMAL_AMOUNT)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MISSING_HEADER"))
                .andExpect(jsonPath("$.message").value("Mandatory header 'Idempotency-Key' is missing."))
                .andExpect(jsonPath("$.details[0].field").value("Idempotency-Key"));

        verify(depositService, never()).createDeposit(any());
    }

    @Test
    @DisplayName("a missing X-Client-Id is rejected")
    void missingClientIdIsRejected() throws Exception {
        mockMvc.perform(post("/v1/deposits")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(DepositController.IDEMPOTENCY_KEY_HEADER, KEY)
                        .content(TestFixtures.requestJson(TestFixtures.NORMAL_AMOUNT)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MISSING_HEADER"))
                .andExpect(jsonPath("$.details[0].field").value("X-Client-Id"));

        verify(depositService, never()).createDeposit(any());
    }

    @Test
    @DisplayName("a blank Idempotency-Key is rejected")
    void blankIdempotencyKeyIsRejected() throws Exception {
        mockMvc.perform(post("/v1/deposits")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(DepositController.IDEMPOTENCY_KEY_HEADER, "   ")
                        .header(DepositController.CLIENT_ID_HEADER, TestFixtures.CLIENT_ID)
                        .content(TestFixtures.requestJson(TestFixtures.NORMAL_AMOUNT)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

        verify(depositService, never()).createDeposit(any());
    }

    @Test
    @DisplayName("a too short Idempotency-Key is rejected")
    void tooShortIdempotencyKeyIsRejected() throws Exception {
        mockMvc.perform(post("/v1/deposits")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(DepositController.IDEMPOTENCY_KEY_HEADER, "abc")
                        .header(DepositController.CLIENT_ID_HEADER, TestFixtures.CLIENT_ID)
                        .content(TestFixtures.requestJson(TestFixtures.NORMAL_AMOUNT)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
    }

    // ------------------------------------------------------------------
    // Body validation
    // ------------------------------------------------------------------

    @ParameterizedTest(name = "tenureMonths={0} is rejected")
    @CsvSource({"0", "3", "5", "121", "-12"})
    @DisplayName("an out of range tenure is rejected")
    void invalidTenureIsRejected(int tenureMonths) throws Exception {
        mockMvc.perform(post("/v1/deposits")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(DepositController.IDEMPOTENCY_KEY_HEADER, KEY)
                        .header(DepositController.CLIENT_ID_HEADER, TestFixtures.CLIENT_ID)
                        .content(TestFixtures.requestJson(TestFixtures.NORMAL_AMOUNT, tenureMonths)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.details[0].field").value("tenureMonths"))
                .andExpect(jsonPath("$.details[0].message").value("tenureMonths must be between 6 and 120"));

        verify(depositService, never()).createDeposit(any());
    }

    @Test
    @DisplayName("every invalid field is reported, not just the first")
    void reportsAllFieldViolations() throws Exception {
        String body = """
                {"customerRef":"","sourceAccount":"abc","amount":-1,"tenureMonths":2}
                """;

        mockMvc.perform(post("/v1/deposits")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(DepositController.IDEMPOTENCY_KEY_HEADER, KEY)
                        .header(DepositController.CLIENT_ID_HEADER, TestFixtures.CLIENT_ID)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.details.length()").value(org.hamcrest.Matchers.greaterThanOrEqualTo(4)));
    }

    @ParameterizedTest(name = "sourceAccount=''{0}'' is rejected")
    @CsvSource({"12345678", "1234567890123456789", "50123456789a", "'5012 3456 7890'"})
    @DisplayName("a malformed source account is rejected")
    void invalidSourceAccountIsRejected(String sourceAccount) throws Exception {
        String body = """
                {"customerRef":"CUST-1","sourceAccount":"%s","amount":25000,"tenureMonths":12}
                """.formatted(sourceAccount);

        mockMvc.perform(post("/v1/deposits")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(DepositController.IDEMPOTENCY_KEY_HEADER, KEY)
                        .header(DepositController.CLIENT_ID_HEADER, TestFixtures.CLIENT_ID)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.details[0].field").value("sourceAccount"));
    }

    @Test
    @DisplayName("amounts 13, 500 and 999 pass validation and reach the service")
    void specialAmountsAreValid() throws Exception {
        when(depositService.createDeposit(any())).thenReturn(DepositOutcome.created(success()));

        for (BigDecimal amount : new BigDecimal[]{
                TestFixtures.BUSINESS_FAILURE_AMOUNT,
                TestFixtures.BANK_DOWN_AMOUNT,
                TestFixtures.SLOW_BANK_AMOUNT}) {

            mockMvc.perform(post("/v1/deposits")
                            .contentType(MediaType.APPLICATION_JSON)
                            .header(DepositController.IDEMPOTENCY_KEY_HEADER, KEY)
                            .header(DepositController.CLIENT_ID_HEADER, TestFixtures.CLIENT_ID)
                            .content(TestFixtures.requestJson(amount)))
                    .andExpect(status().isCreated());
        }
    }

    @Test
    @DisplayName("a malformed JSON body is a clean 400, never a stack trace")
    void malformedJsonIsRejected() throws Exception {
        mockMvc.perform(post("/v1/deposits")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(DepositController.IDEMPOTENCY_KEY_HEADER, KEY)
                        .header(DepositController.CLIENT_ID_HEADER, TestFixtures.CLIENT_ID)
                        .content("{\"customerRef\": "))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"))
                .andExpect(content().string(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("com.fasterxml"))));
    }

    @Test
    @DisplayName("an absent body is a clean 400")
    void missingBodyIsRejected() throws Exception {
        mockMvc.perform(post("/v1/deposits")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(DepositController.IDEMPOTENCY_KEY_HEADER, KEY)
                        .header(DepositController.CLIENT_ID_HEADER, TestFixtures.CLIENT_ID))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
    }

    @Test
    @DisplayName("a wrong content type is rejected with 415")
    void wrongContentTypeIsRejected() throws Exception {
        mockMvc.perform(post("/v1/deposits")
                        .contentType(MediaType.TEXT_PLAIN)
                        .header(DepositController.IDEMPOTENCY_KEY_HEADER, KEY)
                        .header(DepositController.CLIENT_ID_HEADER, TestFixtures.CLIENT_ID)
                        .content("hello"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_MEDIA_TYPE"));
    }

    @Test
    @DisplayName("an unsupported method is rejected with 405")
    void unsupportedMethodIsRejected() throws Exception {
        mockMvc.perform(put("/v1/deposits")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.code").value("METHOD_NOT_ALLOWED"));
    }

    // ------------------------------------------------------------------
    // Bank failures surfaced through HTTP
    // ------------------------------------------------------------------

    @Test
    @DisplayName("BANK_UNAVAILABLE is a 503 with a safe message")
    void bankUnavailableIs503() throws Exception {
        when(depositService.createDeposit(any()))
                .thenThrow(BankUnavailableException.serviceUnavailable(BankOperation.CREATE_FD));

        mockMvc.perform(post("/v1/deposits")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(DepositController.IDEMPOTENCY_KEY_HEADER, KEY)
                        .header(DepositController.CLIENT_ID_HEADER, TestFixtures.CLIENT_ID)
                        .content(TestFixtures.requestJson(TestFixtures.BANK_DOWN_AMOUNT)))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("BANK_UNAVAILABLE"))
                .andExpect(jsonPath("$.message").value(
                        org.hamcrest.Matchers.containsString("was not created")));
    }

    @Test
    @DisplayName("an open circuit breaker is a 503 CIRCUIT_OPEN")
    void circuitOpenIs503() throws Exception {
        CircuitBreaker breaker = CircuitBreaker.ofDefaults("bankClient");
        breaker.transitionToOpenState();

        when(depositService.createDeposit(any()))
                .thenThrow(CallNotPermittedException.createCallNotPermittedException(breaker));

        mockMvc.perform(post("/v1/deposits")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(DepositController.IDEMPOTENCY_KEY_HEADER, KEY)
                        .header(DepositController.CLIENT_ID_HEADER, TestFixtures.CLIENT_ID)
                        .content(TestFixtures.requestJson(TestFixtures.NORMAL_AMOUNT)))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("CIRCUIT_OPEN"));
    }

    @Test
    @DisplayName("an unexpected exception never leaks its message")
    void unexpectedExceptionIsSanitised() throws Exception {
        when(depositService.createDeposit(any()))
                .thenThrow(new IllegalStateException("account 501234567890 blew up at com.internal.Foo"));

        mockMvc.perform(post("/v1/deposits")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(DepositController.IDEMPOTENCY_KEY_HEADER, KEY)
                        .header(DepositController.CLIENT_ID_HEADER, TestFixtures.CLIENT_ID)
                        .content(TestFixtures.requestJson(TestFixtures.NORMAL_AMOUNT)))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
                .andExpect(content().string(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("501234567890"))))
                .andExpect(content().string(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("com.internal.Foo"))));
    }

    // ------------------------------------------------------------------
    // GET endpoint
    // ------------------------------------------------------------------

    @Test
    @DisplayName("returns a known deposit")
    void getReturnsKnownDeposit() throws Exception {
        when(depositService.getDeposit(REF)).thenReturn(
                new DepositResponse(REF, DepositStatus.SUCCESS, null, "****1234",
                        null, null, null, "Fixed deposit created successfully."));

        mockMvc.perform(get("/v1/deposits/{ref}", REF))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.transactionRef").value(REF))
                .andExpect(jsonPath("$.status").value("SUCCESS"))
                .andExpect(jsonPath("$.maskedFdAccountNumber").value("****1234"));
    }

    @Test
    @DisplayName("an unknown reference is a 404 with a stable code")
    void getUnknownReferenceIs404() throws Exception {
        when(depositService.getDeposit(anyString()))
                .thenThrow(new DepositNotFoundException(REF));

        mockMvc.perform(get("/v1/deposits/{ref}", REF))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("TRANSACTION_NOT_FOUND"))
                .andExpect(jsonPath("$.transactionRef").value(REF));
    }

    @ParameterizedTest(name = "reference ''{0}'' is rejected")
    @CsvSource({"NOTAREF", "FD123", "XX6e37f91a3eb73bd192", "FD6e37f91a3eb73bd19z"})
    @DisplayName("a malformed reference is rejected without calling the bank")
    void malformedReferenceIsRejected(String reference) throws Exception {
        mockMvc.perform(get("/v1/deposits/{ref}", reference))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.details[0].field").value("transactionRef"));

        verify(depositService, never()).getDeposit(anyString());
    }

    @Test
    @DisplayName("a status read timeout is a 504")
    void statusTimeoutIs504() throws Exception {
        when(depositService.getDeposit(anyString()))
                .thenThrow(BankTimeoutException.readTimeout(BankOperation.STATUS_READ, null));

        mockMvc.perform(get("/v1/deposits/{ref}", REF))
                .andExpect(status().isGatewayTimeout())
                .andExpect(jsonPath("$.code").value("BANK_TIMEOUT"));
    }

    @Test
    @DisplayName("a malformed bank response is a 502")
    void bankProtocolErrorIs502() throws Exception {
        when(depositService.getDeposit(anyString()))
                .thenThrow(BankProtocolException.contractViolation(BankOperation.STATUS_READ, "bad status"));

        mockMvc.perform(get("/v1/deposits/{ref}", REF))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.code").value("BANK_PROTOCOL_ERROR"));
    }
}
