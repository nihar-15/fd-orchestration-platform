package com.fdplatform.banksimulator.dto;

public class BankErrorResponse {

    private String code;

    public BankErrorResponse() {
    }

    public BankErrorResponse(String code) {
        this.code = code;
    }

    public String getCode() {
        return code;
    }
}
