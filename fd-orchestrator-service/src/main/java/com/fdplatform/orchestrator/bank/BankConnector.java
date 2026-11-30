package com.fdplatform.orchestrator.bank;

import java.io.IOException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import com.fdplatform.orchestrator.bank.dto.BankFdCreateRequest;
import com.fdplatform.orchestrator.bank.dto.BankFdErrorResponse;
import com.fdplatform.orchestrator.bank.dto.BankFdTransactionResponse;
import com.fdplatform.orchestrator.bank.dto.BankTransactionStatus;
import com.fdplatform.orchestrator.bank.exception.BankDuplicateTransactionException;
import com.fdplatform.orchestrator.bank.exception.BankIntegrationException;
import com.fdplatform.orchestrator.bank.exception.BankProtocolException;
import com.fdplatform.orchestrator.bank.exception.BankTechnicalException;
import com.fdplatform.orchestrator.bank.exception.BankUnavailableException;
import com.fdplatform.orchestrator.config.BankClientProperties;
import com.fdplatform.orchestrator.config.BankRestClientConfig;

/**
 * The only class in the service that speaks HTTP to the bank.
 *
 * <p>It owns two guarantees:
 *
 * <ul>
 *   <li>{@link #fetchTransaction(String)} is safe and may be repeated. It retries
 *       at most {@code fdplatform.bank.status-read-max-retries} times, and only
 *       when the failure was at the transport layer.</li>
 *   <li>{@link #createFixedDeposit(BankFdCreateRequest)} is unsafe and is issued
 *       <strong>exactly once</strong>. There is no retry here, nor in the HTTP
 *       client underneath it.</li>
 * </ul>
 */
@Component
public class BankConnector {

    private static final Logger log = LoggerFactory.getLogger(BankConnector.class);

    private static final String STATUS_PATH = "/fake-bank/transactions/{transactionRef}";
    private static final String CREATE_PATH = "/fake-bank/fd";

    private final RestClient bankRestClient;
    private final BankExceptionTranslator exceptionTranslator;
    private final BankClientProperties properties;

    public BankConnector(@Qualifier(BankRestClientConfig.BANK_REST_CLIENT) RestClient bankRestClient,
                         BankExceptionTranslator exceptionTranslator,
                         BankClientProperties properties) {
        this.bankRestClient = bankRestClient;
        this.exceptionTranslator = exceptionTranslator;
        this.properties = properties;
    }

    // ------------------------------------------------------------------
    // Status read - safe, repeatable
    // ------------------------------------------------------------------

    /**
     * Asks the bank what it knows about a reference.
     *
     * <p>Because {@code GET} is safe, a transport level failure is retried once
     * (configurable). HTTP answers - including 404 and 503 - are never retried:
     * the bank has already made up its mind and hammering it would only make a
     * bad situation worse.
     *
     * @throws BankTechnicalException when no usable answer could be obtained
     */
    public BankLookupResult fetchTransaction(String transactionRef) {

        int attempts = properties.statusReadAttempts();
        BankTechnicalException lastFailure = null;

        for (int attempt = 1; attempt <= attempts; attempt++) {
            try {
                return doFetchTransaction(transactionRef);
            } catch (BankTechnicalException ex) {
                lastFailure = ex;

                boolean canRetry = attempt < attempts && ex.isRepeatable();
                log.warn("bank.status.failed ref={} attempt={}/{} transport={} retrying={} cause={}",
                        transactionRef, attempt, attempts, ex.isTransportLevel(), canRetry,
                        ex.getClass().getSimpleName());

                if (!canRetry) {
                    break;
                }
                pauseBeforeRetry();
            }
        }

        throw lastFailure;
    }

    private BankLookupResult doFetchTransaction(String transactionRef) {
        try {
            return bankRestClient.get()
                    .uri(STATUS_PATH, transactionRef)
                    .exchange((request, response) -> handleStatusResponse(transactionRef, response));

        } catch (BankIntegrationException ex) {
            throw ex;
        } catch (Exception ex) {
            throw exceptionTranslator.translate(BankOperation.STATUS_READ, ex);
        }
    }

    private BankLookupResult handleStatusResponse(String transactionRef,
                                                  RestClient.RequestHeadersSpec.ConvertibleClientHttpResponse response)
            throws IOException {

        int status = response.getStatusCode().value();

        if (status == HttpStatus.OK.value()) {
            BankFdTransactionResponse body =
                    readBody(response, BankFdTransactionResponse.class, BankOperation.STATUS_READ);
            validateTransactionBody(body, BankOperation.STATUS_READ);

            log.debug("bank.status.found ref={} status={}", transactionRef, body.status());
            return BankLookupResult.found(body);
        }

        if (status == HttpStatus.NOT_FOUND.value()) {
            log.debug("bank.status.absent ref={}", transactionRef);
            return BankLookupResult.notFound();
        }

        if (status == HttpStatus.SERVICE_UNAVAILABLE.value()) {
            throw BankUnavailableException.serviceUnavailable(BankOperation.STATUS_READ);
        }

        log.warn("bank.status.unexpectedStatus ref={} httpStatus={} bankCode={}",
                transactionRef, status, readErrorCode(response));
        throw BankProtocolException.unexpectedStatus(BankOperation.STATUS_READ, status);
    }

    // ------------------------------------------------------------------
    // Create - unsafe, issued exactly once
    // ------------------------------------------------------------------

    /**
     * Issues the fixed deposit creation. Called at most once per customer
     * request and never replayed automatically.
     *
     * @throws BankDuplicateTransactionException when the bank reports HTTP 409,
     *         which proves a fixed deposit for this reference already exists
     * @throws BankUnavailableException when the bank answered 503 or was never
     *         reached, i.e. the deposit provably was not created
     * @throws com.fdplatform.orchestrator.bank.exception.BankTimeoutException
     *         when the outcome is unknown
     */
    public BankFdTransactionResponse createFixedDeposit(BankFdCreateRequest request) {
        try {
            return bankRestClient.post()
                    .uri(CREATE_PATH)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(request)
                    .exchange((httpRequest, response) ->
                            handleCreateResponse(request.transactionRef(), httpRequest, response));

        } catch (BankIntegrationException ex) {
            throw ex;
        } catch (Exception ex) {
            throw exceptionTranslator.translate(BankOperation.CREATE_FD, ex);
        }
    }

    private BankFdTransactionResponse handleCreateResponse(
            String transactionRef,
            org.springframework.http.HttpRequest httpRequest,
            RestClient.RequestHeadersSpec.ConvertibleClientHttpResponse response) throws IOException {

        int status = response.getStatusCode().value();

        if (status == HttpStatus.OK.value() || status == HttpStatus.CREATED.value()) {
            BankFdTransactionResponse body =
                    readBody(response, BankFdTransactionResponse.class, BankOperation.CREATE_FD);
            validateTransactionBody(body, BankOperation.CREATE_FD);

            log.info("bank.create.answered ref={} bankStatus={}", transactionRef, body.status());
            return body;
        }

        if (status == HttpStatus.CONFLICT.value()) {
            // The bank's duplicate guard fired. Nothing new was created.
            String code = readErrorCode(response);
            log.info("bank.create.duplicate ref={} code={}", transactionRef, code);
            throw new BankDuplicateTransactionException(transactionRef);
        }

        if (status == HttpStatus.SERVICE_UNAVAILABLE.value()) {
            log.warn("bank.create.unavailable ref={}", transactionRef);
            throw BankUnavailableException.serviceUnavailable(BankOperation.CREATE_FD);
        }

        log.warn("bank.create.unexpectedStatus ref={} httpStatus={} uri={} bankCode={}",
                transactionRef, status, httpRequest.getURI(), readErrorCode(response));
        throw BankProtocolException.unexpectedStatus(BankOperation.CREATE_FD, status);
    }

    // ------------------------------------------------------------------
    // Shared helpers
    // ------------------------------------------------------------------

    private <T> T readBody(RestClient.RequestHeadersSpec.ConvertibleClientHttpResponse response,
                           Class<T> type,
                           BankOperation operation) {
        T body;
        try {
            body = response.bodyTo(type);
        } catch (Exception ex) {
            throw BankProtocolException.unreadableBody(operation, ex);
        }
        if (body == null) {
            throw BankProtocolException.contractViolation(operation, "empty response body");
        }
        return body;
    }

    private void validateTransactionBody(BankFdTransactionResponse body, BankOperation operation) {
        if (BankTransactionStatus.fromWire(body.status()) == null) {
            throw BankProtocolException.contractViolation(operation,
                    "unrecognised transaction status");
        }
    }

    /** Best effort read of the bank's error code; never fails the call on its own. */
    private String readErrorCode(RestClient.RequestHeadersSpec.ConvertibleClientHttpResponse response) {
        try {
            BankFdErrorResponse error = response.bodyTo(BankFdErrorResponse.class);
            return error == null ? null : error.code();
        } catch (Exception ex) {
            return null;
        }
    }

    private void pauseBeforeRetry() {
        long millis = properties.statusReadRetryBackoff().toMillis();
        if (millis <= 0) {
            return;
        }
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
}
