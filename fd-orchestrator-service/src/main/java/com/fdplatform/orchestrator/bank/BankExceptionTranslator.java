package com.fdplatform.orchestrator.bank;

import java.io.IOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;

import org.apache.hc.client5.http.ConnectTimeoutException;
import org.apache.hc.client5.http.HttpHostConnectException;

import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;

import com.fdplatform.orchestrator.bank.exception.BankProtocolException;
import com.fdplatform.orchestrator.bank.exception.BankTechnicalException;
import com.fdplatform.orchestrator.bank.exception.BankTimeoutException;
import com.fdplatform.orchestrator.bank.exception.BankUnavailableException;

/**
 * Turns low level HTTP client failures into the service's own vocabulary.
 *
 * <p>The only question this class really answers is:
 * <em>"could the bank have applied the request?"</em>
 *
 * <ul>
 *   <li>Never connected (refused, unknown host, connect timeout, no pooled
 *       connection available) - the request never left us, so the outcome is
 *       <strong>certain</strong>: nothing happened. Mapped to
 *       {@link BankUnavailableException}.</li>
 *   <li>Connected, then no answer in time or the socket broke - the request may
 *       already have been processed, so the outcome is <strong>uncertain</strong>.
 *       Mapped to {@link BankTimeoutException}.</li>
 *   <li>Answered, but unparseable - also uncertain. Mapped to
 *       {@link BankProtocolException}.</li>
 * </ul>
 *
 * <p>Getting this wrong in either direction is a real money bug: calling an
 * uncertain outcome "failed" invites the customer to create a second fixed
 * deposit, while calling a certain failure "pending" strands the customer's
 * money in limbo for no reason.
 */
@Component
public class BankExceptionTranslator {

    /**
     * @param operation which bank call failed
     * @param throwable the raw failure thrown by {@code RestClient}
     * @return the typed equivalent; never {@code null}
     */
    public BankTechnicalException translate(BankOperation operation, Throwable throwable) {

        Throwable cause = rootCause(throwable);

        // --- definitely never reached the bank -------------------------------
        // ConnectTimeoutException must be checked before SocketTimeoutException:
        // in HttpClient 5 both extend InterruptedIOException, and only the latter
        // means "the request was already on the wire".
        if (cause instanceof ConnectTimeoutException
                || cause instanceof HttpHostConnectException
                || cause instanceof ConnectException
                || cause instanceof UnknownHostException
                || cause instanceof NoRouteToHostException) {
            return BankUnavailableException.notReachable(operation, throwable);
        }

        // --- sent, but no usable answer --------------------------------------
        if (cause instanceof SocketTimeoutException) {
            return BankTimeoutException.readTimeout(operation, throwable);
        }

        if (throwable instanceof ResourceAccessException || cause instanceof IOException) {
            // An I/O error that is not a connect failure happened after the
            // request was handed to the socket. Treat the outcome as unknown.
            return BankTimeoutException.inFlightIoFailure(operation, throwable);
        }

        if (throwable instanceof RestClientException) {
            // Deserialization / conversion problem: the bank answered something
            // we cannot interpret.
            return BankProtocolException.unreadableBody(operation, throwable);
        }

        return new BankProtocolException(operation, "unexpected bank integration failure", throwable);
    }

    /**
     * Walks to the most specific cause. {@code NestedExceptionUtils} is not used
     * here so the behaviour stays obvious and directly unit-testable.
     */
    private Throwable rootCause(Throwable throwable) {
        Throwable current = throwable;
        while (current != null && current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        return current;
    }
}
