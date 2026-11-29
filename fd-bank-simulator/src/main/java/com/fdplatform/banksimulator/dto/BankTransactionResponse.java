
package com.fdplatform.banksimulator.dto;

import java.math.BigDecimal;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Response returned by the simulated bank")
public class BankTransactionResponse {

    @Schema(example = "FD1a2b3c4d5e6f7a8b9c")
    private String transactionRef;

    @Schema(
        description = "Bank transaction outcome",
        allowableValues = {"SUCCESS", "FAILED"},
        example = "SUCCESS"
    )
    private String status;

    @Schema(
        description = "Generated fixed deposit account number",
        example = "FD9000001234"
    )
    private String fdAccountNumber;

    @Schema(
        description = "Reason for business rejection, if applicable",
        example = "INSUFFICIENT_FUNDS"
    )
    private String reason;


    public BankTransactionResponse() {
    }

    public BankTransactionResponse(
            String transactionRef,
            String status,
            String fdAccountNumber,
            String reason) {
        this.transactionRef = transactionRef;
        this.status = status;
        this.fdAccountNumber = fdAccountNumber;
        this.reason = reason;
    }

    public String getTransactionRef() {
        return transactionRef;
    }

    public String getStatus() {
        return status;
    }

    public String getFdAccountNumber() {
        return fdAccountNumber;
    }

    public String getReason() {
        return reason;
    }
}
