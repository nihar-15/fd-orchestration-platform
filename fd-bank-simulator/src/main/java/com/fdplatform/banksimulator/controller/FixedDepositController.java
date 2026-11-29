
package com.fdplatform.banksimulator.controller;

import com.fdplatform.banksimulator.services.FixedDepositService;
import com.fdplatform.banksimulator.dto.CreateFdRequest;
import com.fdplatform.banksimulator.dto.BankTransactionResponse;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.bind.annotation.PostMapping;

@RestController
@RequestMapping("/fake-bank")
public class FixedDepositController {

    private final FixedDepositService fixedDepositService;

    public FixedDepositController(FixedDepositService fixedDepositService) {
        this.fixedDepositService = fixedDepositService;
    }

    @PostMapping("/fd")
    public ResponseEntity<BankTransactionResponse> createFixedDeposit(
            @RequestBody CreateFdRequest request) {

        BankTransactionResponse response =
                fixedDepositService.createFixedDeposit(request);

        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @GetMapping("/transactions/{transactionRef}")
    public ResponseEntity<BankTransactionResponse> getTransactionStatus(
            @PathVariable String transactionRef) {

        BankTransactionResponse response =
                fixedDepositService.getTransactionStatus(transactionRef);

        return ResponseEntity.ok(response);
    }
}
