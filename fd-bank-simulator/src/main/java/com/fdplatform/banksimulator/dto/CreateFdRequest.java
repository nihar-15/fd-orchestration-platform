package com.fdplatform.banksimulator.dto;


import java.math.BigDecimal;

public class CreateFdRequest {

    private String transactionRef;
    private String customerRef;
    private String sourceAccount;
    private BigDecimal amount;
    private Integer tenureMonths;

    public CreateFdRequest() {
    }

    public CreateFdRequest(
            String transactionRef,
            String customerRef,
            String sourceAccount,
            BigDecimal amount,
            Integer tenureMonths) {
        this.transactionRef = transactionRef;
        this.customerRef = customerRef;
        this.sourceAccount = sourceAccount;
        this.amount = amount;
        this.tenureMonths = tenureMonths;
    }

    public String getTransactionRef() {
        return transactionRef;
    }

    public void setTransactionRef(String transactionRef) {
        this.transactionRef = transactionRef;
    }

    public String getCustomerRef() {
        return customerRef;
    }

    public void setCustomerRef(String customerRef) {
        this.customerRef = customerRef;
    }

    public String getSourceAccount() {
        return sourceAccount;
    }

    public void setSourceAccount(String sourceAccount) {
        this.sourceAccount = sourceAccount;
    }

    public BigDecimal getAmount() {
        return amount;
    }

    public void setAmount(BigDecimal amount) {
        this.amount = amount;
    }

    public Integer getTenureMonths() {
        return tenureMonths;
    }

    public void setTenureMonths(Integer tenureMonths) {
        this.tenureMonths = tenureMonths;
    }
}
