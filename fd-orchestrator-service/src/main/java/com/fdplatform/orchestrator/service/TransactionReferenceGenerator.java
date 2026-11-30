package com.fdplatform.orchestrator.service;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import org.springframework.stereotype.Component;
import org.springframework.util.Assert;

/**
 * Derives the bank-facing transaction reference from the caller's identity.
 *
 * <p>This class is the whole reason the Deposit Service can stay stateless. The
 * reference is a pure function of {@code (X-Client-Id, Idempotency-Key)}:
 *
 * <pre>
 *     ref = "FD" + first 18 hex chars of UUID.nameUUIDFromBytes(clientId + US + idempotencyKey)
 * </pre>
 *
 * <p>Because the same inputs always produce the same reference, a customer retry
 * maps onto the <em>same</em> row inside the bank. The bank therefore becomes the
 * single source of truth for "has this deposit already been made?", and the
 * Deposit Service never has to remember anything between requests.
 *
 * <p>The two inputs are joined with the ASCII Unit Separator (0x1F) rather than a
 * printable character. A printable separator would let {@code ("ab", "c")} and
 * {@code ("a", "bc")} collide; 0x1F cannot appear in an HTTP header value, so the
 * encoding is unambiguous.
 *
 * <p>The reference deliberately does <strong>not</strong> depend on the request
 * body. An idempotency key identifies an <em>attempt</em>, not a payload, so a
 * retry that carries a slightly different body must still resolve to the original
 * outcome instead of silently creating a second fixed deposit.
 */
@Component
public class TransactionReferenceGenerator {

    /** Prefix required by the bank for fixed deposit references. */
    public static final String PREFIX = "FD";

    /** Total reference length mandated by the bank contract. */
    public static final int REFERENCE_LENGTH = 20;

    private static final int HEX_CHARS = REFERENCE_LENGTH - PREFIX.length();

    /** ASCII Unit Separator: impossible inside an HTTP header value. */
    private static final char SEPARATOR = '\u001F';

    /**
     * @param clientId       value of the mandatory {@code X-Client-Id} header
     * @param idempotencyKey value of the mandatory {@code Idempotency-Key} header
     * @return a stable 20 character reference, e.g. {@code FD3f2a8c91b04e7d6a52}
     */
    public String generate(String clientId, String idempotencyKey) {
        Assert.hasText(clientId, "clientId must not be empty");
        Assert.hasText(idempotencyKey, "idempotencyKey must not be empty");

        String seed = clientId + SEPARATOR + idempotencyKey;

        UUID deterministicUuid =
                UUID.nameUUIDFromBytes(seed.getBytes(StandardCharsets.UTF_8));

        String hex = deterministicUuid.toString().replace("-", "");

        return PREFIX + hex.substring(0, HEX_CHARS);
    }
}
