package com.fdplatform.orchestrator.config;

import java.time.Duration;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Externalised configuration for every bank HTTP call.
 *
 * <p>Nothing here is hard-coded in Java: timeouts, pool sizes and the status-read
 * retry budget are all tunable per environment via {@code application.yaml} or
 * the matching {@code FDPLATFORM_BANK_*} environment variables.
 *
 * @param baseUrl                root URL of the Fake Bank, e.g. {@code http://localhost:8081}
 * @param connectTimeout         how long to wait for a TCP connection
 * @param readTimeout            how long to wait for the response; defaults to 2 seconds
 * @param statusReadMaxRetries   extra attempts for a <em>status read</em> only (default 1)
 * @param statusReadRetryBackoff pause before the single status-read retry
 * @param maxConnectionsTotal    connection pool ceiling
 * @param maxConnectionsPerRoute per-host connection ceiling
 */
@Validated
@ConfigurationProperties(prefix = "fdplatform.bank")
public record BankClientProperties(

        @NotBlank
        String baseUrl,

        @NotNull
        Duration connectTimeout,

        @NotNull
        Duration readTimeout,

        @Min(0) @Max(3)
        int statusReadMaxRetries,

        @NotNull
        Duration statusReadRetryBackoff,

        @Min(1) @Max(2000)
        int maxConnectionsTotal,

        @Min(1) @Max(2000)
        int maxConnectionsPerRoute) {

    /** Total number of status-read attempts, i.e. the first try plus the retries. */
    public int statusReadAttempts() {
        return statusReadMaxRetries + 1;
    }
}
