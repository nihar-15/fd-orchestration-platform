package com.fdplatform.banksimulator.services;

import com.fdplatform.banksimulator.dto.BankTransactionResponse;
import com.fdplatform.banksimulator.dto.CreateFdRequest;
import com.fdplatform.banksimulator.exceptions.BankUnavailableException;
import com.fdplatform.banksimulator.exceptions.DuplicateTransactionException;
import com.fdplatform.banksimulator.exceptions.TransactionNotFoundException;


import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

@Service
public class FixedDepositService {

    private final Map<String, BankTransactionResponse> transactions =
            new ConcurrentHashMap<>();

    private final AtomicLong accountSequence =
            new AtomicLong(1234);

    public BankTransactionResponse createFixedDeposit(
            CreateFdRequest request) {

        String transactionRef = request.getTransactionRef();

        // Amount 500: bank is unavailable.
        // Do not record this transaction.
        if (request.getAmount().compareTo(BigDecimal.valueOf(500)) == 0) {
            throw new BankUnavailableException();
        }

        // Amount 13: business rejection.
        if (request.getAmount().compareTo(BigDecimal.valueOf(13)) == 0) {

            BankTransactionResponse failedResponse =
                    new BankTransactionResponse(
                            transactionRef,
                            "FAILED",
                            null,
                            "INSUFFICIENT_FUNDS"
                    );

            BankTransactionResponse existing =
                    transactions.putIfAbsent(transactionRef, failedResponse);

            if (existing != null) {
                throw new DuplicateTransactionException();
            }

            return failedResponse;
        }

        // Normal success, including amount 999.
        String fdAccountNumber =
                "FD" + accountSequence.incrementAndGet();

        BankTransactionResponse successResponse =
                new BankTransactionResponse(
                        transactionRef,
                        "SUCCESS",
                        fdAccountNumber,
                        null
                );

        // Atomic duplicate check and insertion.
        BankTransactionResponse existing =
                transactions.putIfAbsent(transactionRef, successResponse);

        if (existing != null) {
            throw new DuplicateTransactionException();
        }

        // Amount 999: record first, then simulate slow bank response.
        if (request.getAmount().compareTo(BigDecimal.valueOf(999)) == 0) {
            try {
                Thread.sleep(5000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new BankUnavailableException();
            }
        }

        return successResponse;
    }

    public BankTransactionResponse getTransactionStatus(
            String transactionRef) {

        BankTransactionResponse response = transactions.get(transactionRef);

        if (response == null) {
            throw new TransactionNotFoundException();
        }

        return response;
    }
}
