package com.fdplatform.orchestrator.service;

import com.fdplatform.orchestrator.api.dto.DepositRequest;

/**
 * Everything the service needs for one deposit attempt: the validated body plus
 * the two mandatory headers that together identify the attempt.
 *
 * @param clientId       {@code X-Client-Id}; scopes the idempotency key so two
 *                       tenants can use the same key without colliding
 * @param idempotencyKey {@code Idempotency-Key}; identifies the attempt
 * @param request        the validated customer payload
 */
public record DepositCommand(String clientId, String idempotencyKey, DepositRequest request) {
}
