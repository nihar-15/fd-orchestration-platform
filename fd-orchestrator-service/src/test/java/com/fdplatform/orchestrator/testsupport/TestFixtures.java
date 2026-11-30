package com.fdplatform.orchestrator.testsupport;

import java.math.BigDecimal;

import com.fdplatform.orchestrator.api.dto.DepositRequest;
import com.fdplatform.orchestrator.bank.dto.BankFdTransactionResponse;
import com.fdplatform.orchestrator.service.DepositCommand;

/** Shared builders so each test only states what it actually cares about. */
public final class TestFixtures {

    public static final String CLIENT_ID = "retail-app";
    public static final String SOURCE_ACCOUNT = "501234567890";
    public static final String CUSTOMER_REF = "CUST-1001";

    /** Amounts with special meaning in the Fake Bank. */
    public static final BigDecimal NORMAL_AMOUNT = new BigDecimal("25000");
    public static final BigDecimal BUSINESS_FAILURE_AMOUNT = new BigDecimal("13");
    public static final BigDecimal BANK_DOWN_AMOUNT = new BigDecimal("500");
    public static final BigDecimal SLOW_BANK_AMOUNT = new BigDecimal("999");

    private TestFixtures() {
    }

    public static DepositRequest request() {
        return request(NORMAL_AMOUNT);
    }

    public static DepositRequest request(BigDecimal amount) {
        return new DepositRequest(CUSTOMER_REF, SOURCE_ACCOUNT, amount, 12);
    }

    public static DepositCommand command(String idempotencyKey) {
        return new DepositCommand(CLIENT_ID, idempotencyKey, request());
    }

    public static DepositCommand command(String idempotencyKey, BigDecimal amount) {
        return new DepositCommand(CLIENT_ID, idempotencyKey, request(amount));
    }

    public static BankFdTransactionResponse bankSuccess(String transactionRef) {
        return new BankFdTransactionResponse(transactionRef, "SUCCESS", "FD9000001234", null);
    }

    public static BankFdTransactionResponse bankFailure(String transactionRef) {
        return new BankFdTransactionResponse(transactionRef, "FAILED", null, "INSUFFICIENT_FUNDS");
    }

    /** JSON body for the customer facing endpoint. */
    public static String requestJson(BigDecimal amount, int tenureMonths) {
        return """
                {
                  "customerRef": "%s",
                  "sourceAccount": "%s",
                  "amount": %s,
                  "tenureMonths": %d
                }
                """.formatted(CUSTOMER_REF, SOURCE_ACCOUNT, amount.toPlainString(), tenureMonths);
    }

    public static String requestJson(BigDecimal amount) {
        return requestJson(amount, 12);
    }

    /** JSON the Fake Bank returns for a successful transaction. */
    public static String bankSuccessJson(String transactionRef, String fdAccountNumber) {
        return """
                {"transactionRef":"%s","status":"SUCCESS","fdAccountNumber":"%s","reason":null}
                """.formatted(transactionRef, fdAccountNumber);
    }

    public static String bankFailureJson(String transactionRef) {
        return """
                {"transactionRef":"%s","status":"FAILED","fdAccountNumber":null,"reason":"INSUFFICIENT_FUNDS"}
                """.formatted(transactionRef);
    }

    public static String bankErrorJson(String code) {
        return "{\"code\":\"%s\"}".formatted(code);
    }
}
