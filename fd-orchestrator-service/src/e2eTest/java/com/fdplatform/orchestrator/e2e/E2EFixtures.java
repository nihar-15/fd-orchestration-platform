package com.fdplatform.orchestrator.e2e;

import java.math.BigDecimal;

/** Amounts and payloads whose meaning is defined by the real bank's own code. */
public final class E2EFixtures {

    public static final String CLIENT_ID = "retail-app";
    public static final String CUSTOMER_REF = "CUST-1001";
    public static final String SOURCE_ACCOUNT = "501234567890";

    /** Ordinary amount: the bank creates a fixed deposit and answers at once. */
    public static final BigDecimal NORMAL = new BigDecimal("25000");

    /** The bank records a FAILED transaction with reason INSUFFICIENT_FUNDS. */
    public static final BigDecimal BUSINESS_FAILURE = new BigDecimal("13");

    /** The bank answers 503 and records nothing. */
    public static final BigDecimal BANK_DOWN = new BigDecimal("500");

    /** The bank records SUCCESS first, then sleeps 5 seconds before answering. */
    public static final BigDecimal SLOW_BANK = new BigDecimal("999");

    private E2EFixtures() {
    }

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
}
