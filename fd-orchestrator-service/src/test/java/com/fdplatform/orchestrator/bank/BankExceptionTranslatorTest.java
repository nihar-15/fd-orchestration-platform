package com.fdplatform.orchestrator.bank;

import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;

import org.apache.hc.client5.http.ConnectTimeoutException;
import org.apache.hc.client5.http.HttpHostConnectException;
import org.apache.hc.core5.http.HttpHost;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;

import com.fdplatform.orchestrator.bank.exception.BankProtocolException;
import com.fdplatform.orchestrator.bank.exception.BankTechnicalException;
import com.fdplatform.orchestrator.bank.exception.BankTimeoutException;
import com.fdplatform.orchestrator.bank.exception.BankUnavailableException;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Every assertion here is really about one question: can the bank have applied
 * the request? Misclassifying that is how duplicate fixed deposits get created.
 */
class BankExceptionTranslatorTest {

    private final BankExceptionTranslator translator = new BankExceptionTranslator();

    // ------------------------------------------------------------------
    // Never reached the bank -> outcome is certain
    // ------------------------------------------------------------------

    @Test
    @DisplayName("connection refused means nothing was sent")
    void connectionRefusedIsCertain() {
        BankTechnicalException result = translator.translate(BankOperation.CREATE_FD,
                new ResourceAccessException("I/O error", new ConnectException("Connection refused")));

        assertThat(result).isInstanceOf(BankUnavailableException.class);
        assertThat(result.isOutcomeUncertain()).isFalse();
        assertThat(result.isTransportLevel()).isTrue();
    }

    @Test
    @DisplayName("connect timeout means nothing was sent")
    void connectTimeoutIsCertain() {
        BankTechnicalException result = translator.translate(BankOperation.CREATE_FD,
                new ResourceAccessException("I/O error", new ConnectTimeoutException("connect timed out")));

        assertThat(result).isInstanceOf(BankUnavailableException.class);
        assertThat(result.isOutcomeUncertain()).isFalse();
    }

    @Test
    @DisplayName("host unreachable means nothing was sent")
    void hostConnectFailureIsCertain() {
        BankTechnicalException result = translator.translate(BankOperation.STATUS_READ,
                new ResourceAccessException("I/O error",
                        new HttpHostConnectException("refused", new HttpHost("bank", 8081))));

        assertThat(result).isInstanceOf(BankUnavailableException.class);
        assertThat(result.isOutcomeUncertain()).isFalse();
    }

    @Test
    @DisplayName("unknown host means nothing was sent")
    void unknownHostIsCertain() {
        BankTechnicalException result = translator.translate(BankOperation.CREATE_FD,
                new ResourceAccessException("I/O error", new UnknownHostException("bank")));

        assertThat(result).isInstanceOf(BankUnavailableException.class);
        assertThat(result.isOutcomeUncertain()).isFalse();
    }

    // ------------------------------------------------------------------
    // Sent, but no usable answer -> outcome is UNKNOWN
    // ------------------------------------------------------------------

    @Test
    @DisplayName("read timeout leaves the outcome unknown")
    void readTimeoutIsUncertain() {
        BankTechnicalException result = translator.translate(BankOperation.CREATE_FD,
                new ResourceAccessException("I/O error", new SocketTimeoutException("Read timed out")));

        assertThat(result).isInstanceOf(BankTimeoutException.class);
        assertThat(result.isOutcomeUncertain()).isTrue();
        assertThat(result.isTransportLevel()).isTrue();
    }

    @Test
    @DisplayName("a connect timeout is not mistaken for a read timeout")
    void connectTimeoutIsNotReadTimeout() {
        // Both extend InterruptedIOException in HttpClient 5, so ordering in the
        // translator matters. Getting this backwards would turn a safe "nothing
        // happened" into an unnecessary PENDING.
        BankTechnicalException connect = translator.translate(BankOperation.CREATE_FD,
                new ResourceAccessException("x", new ConnectTimeoutException("connect timed out")));
        BankTechnicalException read = translator.translate(BankOperation.CREATE_FD,
                new ResourceAccessException("x", new SocketTimeoutException("Read timed out")));

        assertThat(connect.isOutcomeUncertain()).isFalse();
        assertThat(read.isOutcomeUncertain()).isTrue();
    }

    @Test
    @DisplayName("a broken socket mid-request leaves the outcome unknown")
    void inFlightIoFailureIsUncertain() {
        BankTechnicalException result = translator.translate(BankOperation.CREATE_FD,
                new ResourceAccessException("I/O error", new IOException("Connection reset")));

        assertThat(result).isInstanceOf(BankTimeoutException.class);
        assertThat(result.isOutcomeUncertain()).isTrue();
    }

    @Test
    @DisplayName("an unreadable response body leaves the outcome unknown")
    void conversionFailureIsUncertain() {
        BankTechnicalException result = translator.translate(BankOperation.CREATE_FD,
                new RestClientException("cannot deserialize"));

        assertThat(result).isInstanceOf(BankProtocolException.class);
        assertThat(result.isOutcomeUncertain()).isTrue();
        assertThat(result.isTransportLevel()).isFalse();
    }

    @Test
    @DisplayName("anything unrecognised is still classified, never propagated raw")
    void unknownFailureIsStillClassified() {
        BankTechnicalException result =
                translator.translate(BankOperation.STATUS_READ, new IllegalStateException("boom"));

        assertThat(result).isInstanceOf(BankProtocolException.class);
        assertThat(result.getOperation()).isEqualTo(BankOperation.STATUS_READ);
    }

    // ------------------------------------------------------------------
    // Repeatability
    // ------------------------------------------------------------------

    @Test
    @DisplayName("a transport failure on a status read may be repeated")
    void statusReadTransportFailureIsRepeatable() {
        BankTechnicalException result = translator.translate(BankOperation.STATUS_READ,
                new ResourceAccessException("x", new ConnectException("refused")));

        assertThat(result.isRepeatable()).isTrue();
    }

    @Test
    @DisplayName("a create is never repeatable, whatever went wrong")
    void createIsNeverRepeatable() {
        assertThat(translator.translate(BankOperation.CREATE_FD,
                new ResourceAccessException("x", new ConnectException("refused"))).isRepeatable()).isFalse();

        assertThat(translator.translate(BankOperation.CREATE_FD,
                new ResourceAccessException("x", new SocketTimeoutException("Read timed out"))).isRepeatable())
                .isFalse();

        assertThat(translator.translate(BankOperation.CREATE_FD,
                new RestClientException("garbage")).isRepeatable()).isFalse();
    }

    @Test
    @DisplayName("an HTTP level failure on a status read is not repeated")
    void httpLevelStatusFailureIsNotRepeatable() {
        // The bank gave a deliberate answer; hammering it would not help.
        assertThat(BankUnavailableException.serviceUnavailable(BankOperation.STATUS_READ).isRepeatable())
                .isFalse();
    }
}
