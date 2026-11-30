package com.fdplatform.orchestrator.config;

import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.util.Timeout;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * Builds the single {@link RestClient} used for every call to the Fake Bank.
 *
 * <p>Apache HttpClient 5 is used rather than the JDK default for two reasons that
 * are both correctness concerns, not performance ones:
 *
 * <ol>
 *   <li>it reports "could not connect" and "connected but no answer in time" as
 *       <em>different</em> exception types, which is exactly the distinction the
 *       service needs to choose between {@code BANK_UNAVAILABLE} and
 *       {@code PENDING};</li>
 *   <li>its automatic request retries can be switched off. They are on by default
 *       for idempotent methods, and leaving them on would silently replay a
 *       failed POST - the one thing this service must never do.</li>
 * </ol>
 */
@Configuration(proxyBeanMethods = false)
public class BankRestClientConfig {

    private static final Logger log = LoggerFactory.getLogger(BankRestClientConfig.class);

    /** Bean name used wherever the bank client is injected. */
    public static final String BANK_REST_CLIENT = "bankRestClient";

    @Bean
    public ClientHttpRequestFactory bankRequestFactory(BankClientProperties properties) {

        ConnectionConfig connectionConfig = ConnectionConfig.custom()
                .setConnectTimeout(Timeout.of(properties.connectTimeout()))
                .build();

        PoolingHttpClientConnectionManager connectionManager =
                PoolingHttpClientConnectionManagerBuilder.create()
                        .setDefaultConnectionConfig(connectionConfig)
                        .setMaxConnTotal(properties.maxConnectionsTotal())
                        .setMaxConnPerRoute(properties.maxConnectionsPerRoute())
                        .build();

        RequestConfig requestConfig = RequestConfig.custom()
                // Waiting for a pooled connection is a connect-style wait.
                .setConnectionRequestTimeout(Timeout.of(properties.connectTimeout()))
                // This is the read timeout: how long we wait for the bank to answer.
                .setResponseTimeout(Timeout.of(properties.readTimeout()))
                .build();

        CloseableHttpClient httpClient = HttpClients.custom()
                .setConnectionManager(connectionManager)
                .setDefaultRequestConfig(requestConfig)
                // Non negotiable: the HTTP layer must never replay a request.
                // Both of these are set deliberately - the flag removes the
                // retry stage, the strategy makes the intent explicit and keeps
                // holding if the stage is ever reinstated.
                .disableAutomaticRetries()
                .setRetryStrategy(NeverRetryStrategy.INSTANCE)
                .disableRedirectHandling()
                .build();

        log.info("bank.restclient.configured baseUrl={} connectTimeoutMs={} readTimeoutMs={} "
                        + "maxConnTotal={} maxConnPerRoute={} automaticRetries=disabled",
                properties.baseUrl(),
                properties.connectTimeout().toMillis(),
                properties.readTimeout().toMillis(),
                properties.maxConnectionsTotal(),
                properties.maxConnectionsPerRoute());

        return new HttpComponentsClientHttpRequestFactory(httpClient);
    }

    @Bean(BANK_REST_CLIENT)
    public RestClient bankRestClient(RestClient.Builder builder,
                                     ClientHttpRequestFactory bankRequestFactory,
                                     BankClientProperties properties) {
        return builder
                .baseUrl(properties.baseUrl())
                .requestFactory(bankRequestFactory)
                .defaultHeader(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
                .build();
    }
}
