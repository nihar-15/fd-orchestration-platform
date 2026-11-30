package com.fdplatform.orchestrator.service;

import com.fdplatform.orchestrator.api.dto.DepositResponse;

/**
 * The service's answer plus one extra bit the HTTP layer needs: whether this
 * particular call is what brought the fixed deposit into existence.
 *
 * <p>{@code created == false} means the deposit already existed and we simply
 * replayed the recorded result - the behaviour that makes the endpoint
 * idempotent. It drives {@code 201 Created} versus {@code 200 OK}.
 */
public record DepositOutcome(DepositResponse response, boolean created) {

    public static DepositOutcome created(DepositResponse response) {
        return new DepositOutcome(response, true);
    }

    public static DepositOutcome replayed(DepositResponse response) {
        return new DepositOutcome(response, false);
    }
}
