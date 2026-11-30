package com.fdplatform.orchestrator.config;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Exposes the bank circuit breaker as a bean so the service can decorate calls
 * explicitly rather than relying on {@code @CircuitBreaker} AOP.
 *
 * <p>That choice is deliberate. The breaker has to wrap a private orchestration
 * method that the service calls on itself, and a self-invocation never passes
 * through a Spring proxy - the annotation would silently do nothing. Explicit
 * decoration also makes the breaker trivially injectable and resettable in
 * tests.
 *
 * <p>The instance is configured in {@code application.yaml} under
 * {@code resilience4j.circuitbreaker.instances.bankClient}: a count based window
 * of five, a 100% failure rate threshold and a 30 second open period, which
 * together mean "open after five consecutive technical failures".
 */
@Configuration(proxyBeanMethods = false)
public class CircuitBreakerConfiguration {

    private static final Logger log = LoggerFactory.getLogger(CircuitBreakerConfiguration.class);

    /** Instance name; must match the key used in application.yaml. */
    public static final String BANK_CIRCUIT_BREAKER = "bankClient";

    @Bean
    public CircuitBreaker bankCircuitBreaker(CircuitBreakerRegistry registry) {

        CircuitBreaker circuitBreaker = registry.circuitBreaker(BANK_CIRCUIT_BREAKER);

        circuitBreaker.getEventPublisher()
                .onStateTransition(event -> log.warn("bank.circuit.transition breaker={} from={} to={}",
                        event.getCircuitBreakerName(),
                        event.getStateTransition().getFromState(),
                        event.getStateTransition().getToState()))
                .onCallNotPermitted(event -> log.warn("bank.circuit.rejected breaker={}",
                        event.getCircuitBreakerName()));

        var config = circuitBreaker.getCircuitBreakerConfig();
        log.info("bank.circuit.configured breaker={} windowSize={} minCalls={} failureRateThreshold={} openFor={}",
                BANK_CIRCUIT_BREAKER,
                config.getSlidingWindowSize(),
                config.getMinimumNumberOfCalls(),
                config.getFailureRateThreshold(),
                config.getWaitIntervalFunctionInOpenState().apply(1));

        return circuitBreaker;
    }
}
