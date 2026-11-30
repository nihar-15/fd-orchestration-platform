package com.fdplatform.orchestrator.bank.dto;

import java.math.BigDecimal;

/**
 * Internal wire model for {@code POST /fake-bank/fd}.
 *
 * <p>Deliberately separate from the public {@code DepositRequest}: the bank
 * contract and the customer-facing contract are allowed to drift independently,
 * and this record carries a {@code transactionRef} that customers never supply.
 */
public record BankFdCreateRequest(
        String transactionRef,
        String customerRef,
        String sourceAccount,
        BigDecimal amount,
        Integer tenureMonths) {
}
