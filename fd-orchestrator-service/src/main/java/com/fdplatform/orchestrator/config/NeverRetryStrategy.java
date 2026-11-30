package com.fdplatform.orchestrator.config;

import java.io.IOException;

import org.apache.hc.client5.http.HttpRequestRetryStrategy;
import org.apache.hc.core5.http.HttpRequest;
import org.apache.hc.core5.http.HttpResponse;
import org.apache.hc.core5.http.protocol.HttpContext;
import org.apache.hc.core5.util.TimeValue;

/**
 * An HTTP retry strategy that never retries anything.
 *
 * <p>Apache HttpClient's default strategy replays idempotent requests after an
 * I/O error and also retries on HTTP 429 and 503. Both behaviours are hazardous
 * here: this service must decide for itself whether a call may be repeated, and
 * a replayed {@code POST /fake-bank/fd} is a duplicate fixed deposit holding
 * real customer money.
 *
 * <p>{@code disableAutomaticRetries()} on the builder already removes the retry
 * stage. This strategy is installed as well so the guarantee is stated
 * explicitly in code rather than resting on one builder flag, and so it survives
 * anyone later reconfiguring the client.
 */
public final class NeverRetryStrategy implements HttpRequestRetryStrategy {

    public static final NeverRetryStrategy INSTANCE = new NeverRetryStrategy();

    private NeverRetryStrategy() {
    }

    @Override
    public boolean retryRequest(HttpRequest request, IOException exception, int execCount,
                                HttpContext context) {
        return false;
    }

    @Override
    public boolean retryRequest(HttpResponse response, int execCount, HttpContext context) {
        return false;
    }

    @Override
    public TimeValue getRetryInterval(HttpResponse response, int execCount, HttpContext context) {
        return TimeValue.ZERO_MILLISECONDS;
    }
}
