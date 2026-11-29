package com.fdplatform.banksimulator.controller;

import com.fdplatform.banksimulator.config.OpenApiConfig;
import com.fdplatform.banksimulator.services.FixedDepositService;
import com.fdplatform.banksimulator.exceptions.DuplicateTransactionException;
import com.fdplatform.banksimulator.exceptions.BankUnavailableException;
import com.fdplatform.banksimulator.exceptions.TransactionNotFoundException;
import com.fdplatform.banksimulator.dto.CreateFdRequest;
import com.fdplatform.banksimulator.dto.BankTransactionResponse;
import com.fdplatform.banksimulator.dto.BankErrorResponse;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.parameters.RequestBody;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/fake-bank")
@Tag(
    name = "Fixed Deposit Operations",
    description = "APIs for creating fixed deposits and checking bank transactions"
)
public class FixedDepositController {

    private final FixedDepositService fixedDepositService;

    public FixedDepositController(FixedDepositService fixedDepositService) {
        this.fixedDepositService = fixedDepositService;
    }

    @PostMapping("/fd")
    @Operation(
        summary = "Create a fixed deposit",
        description = """
            Creates a fixed deposit in the simulated bank.

            Test scenarios based on amount:
            - 13: Business rejection with INSUFFICIENT_FUNDS.
            - 500: Bank unavailable; returns HTTP 503 and does not record the transaction.
            - 999: Records a successful FD and delays the response by 5 seconds.
            - Any other amount: Normal successful creation.

            Reusing a transactionRef returns HTTP 409.
            """
    )
    @ApiResponses({
        @ApiResponse(
            responseCode = "200",
            description = "FD created successfully or business rejection recorded",
            content = @Content(schema = @Schema(implementation = BankTransactionResponse.class))
        ),
        @ApiResponse(
            responseCode = "409",
            description = "Transaction reference already processed",
            content = @Content(schema = @Schema(implementation = BankErrorResponse.class))
        ),
        @ApiResponse(
            responseCode = "503",
            description = "Simulated bank downtime",
            content = @Content(schema = @Schema(implementation = BankErrorResponse.class))
        )
    })
    public ResponseEntity<?> createFixedDeposit(
            @RequestBody(
                description = "Customer and FD details",
                required = true,
                content = @Content(schema = @Schema(implementation = CreateFdRequest.class))
            )
            @org.springframework.web.bind.annotation.RequestBody
            CreateFdRequest request) {

        try {
            BankTransactionResponse response =
                    fixedDepositService.createFixedDeposit(request);

            return ResponseEntity.ok(response);

        } catch (DuplicateTransactionException e) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(new BankErrorResponse("DUPLICATE_TRANSACTION"));

        } catch (BankUnavailableException e) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(new BankErrorResponse("BANK_UNAVAILABLE"));
        }
    }

    @GetMapping("/transactions/{transactionRef}")
    @Operation(
        summary = "Get transaction status",
        description = """
            Retrieves the previously recorded result for a transaction reference.
            Both successful and failed business transactions are retrievable.
            """
    )
    @ApiResponses({
        @ApiResponse(
            responseCode = "200",
            description = "Transaction found",
            content = @Content(schema = @Schema(implementation = BankTransactionResponse.class))
        ),
        @ApiResponse(
            responseCode = "404",
            description = "Transaction reference not found",
            content = @Content(schema = @Schema(implementation = BankErrorResponse.class))
        )
    })
    public ResponseEntity<?> getTransactionStatus(
            @PathVariable
            @io.swagger.v3.oas.annotations.Parameter(
                description = "Unique transaction reference",
                example = "FD1a2b3c4d5e6f7a8b9c"
            )
            String transactionRef) {

        try {
            return ResponseEntity.ok(
                    fixedDepositService.getTransactionStatus(transactionRef)
            );

        } catch (TransactionNotFoundException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(new BankErrorResponse("NOT_FOUND"));
        }
    }
}
