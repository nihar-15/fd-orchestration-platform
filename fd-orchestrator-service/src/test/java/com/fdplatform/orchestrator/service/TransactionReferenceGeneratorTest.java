package com.fdplatform.orchestrator.service;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

/**
 * The reference generator is the foundation of statelessness: if it is not a
 * pure, stable function, idempotency silently stops working.
 */
class TransactionReferenceGeneratorTest {

    private final TransactionReferenceGenerator generator = new TransactionReferenceGenerator();

    @Test
    @DisplayName("produces a 20 character reference starting with FD")
    void producesTwentyCharacterPrefixedReference() {
        String reference = generator.generate("retail-app", "key-success-0001");

        assertThat(reference).hasSize(20);
        assertThat(reference).startsWith("FD");
        assertThat(reference.substring(2)).matches("[0-9a-f]{18}");
    }

    @Test
    @DisplayName("is stable across invocations and JVM runs")
    void isDeterministic() {
        String first = generator.generate("retail-app", "key-success-0001");
        String second = generator.generate("retail-app", "key-success-0001");

        assertThat(first).isEqualTo(second);

        // Golden value: pins the algorithm so an accidental change to the seed
        // encoding cannot slip through. A different value here means every
        // in-flight idempotency key in production would stop resolving.
        assertThat(first).isEqualTo("FD6e37f91a3eb73bd192");
    }

    @Test
    @DisplayName("matches a hand computed UUID.nameUUIDFromBytes value")
    void matchesTheDocumentedAlgorithm() {
        String clientId = "retail-app";
        String idempotencyKey = "key-success-0001";

        String seed = clientId + '\u001F' + idempotencyKey;
        String expected = "FD" + UUID.nameUUIDFromBytes(seed.getBytes(java.nio.charset.StandardCharsets.UTF_8))
                .toString().replace("-", "").substring(0, 18);

        assertThat(generator.generate(clientId, idempotencyKey)).isEqualTo(expected);
    }

    @Test
    @DisplayName("a different idempotency key yields a different reference")
    void differentKeyDifferentReference() {
        assertThat(generator.generate("retail-app", "key-a-00000001"))
                .isNotEqualTo(generator.generate("retail-app", "key-b-00000001"));
    }

    @Test
    @DisplayName("the same key used by two clients never collides")
    void clientIdScopesTheKey() {
        assertThat(generator.generate("retail-app", "shared-key-001"))
                .isNotEqualTo(generator.generate("partner-app", "shared-key-001"));
    }

    @Test
    @DisplayName("the separator makes the two inputs unambiguous")
    void separatorPreventsBoundaryCollisions() {
        // Without a separator both of these would hash the string "abc".
        assertThat(generator.generate("ab", "c-padding-key"))
                .isNotEqualTo(generator.generate("a", "bc-padding-key"));
    }

    @Test
    @DisplayName("stays unique across a large key space")
    void referencesAreWellDistributed() {
        Set<String> references = new HashSet<>();
        for (int i = 0; i < 20_000; i++) {
            references.add(generator.generate("retail-app", "idempotency-key-" + i));
        }
        assertThat(references).hasSize(20_000);
    }

    @Test
    @DisplayName("handles unicode and whitespace in the key without throwing")
    void handlesUnicodeKeys() {
        String reference = generator.generate("клиент-app", "ключ-идемпотентности-001");

        assertThat(reference).hasSize(20).startsWith("FD");
    }

    @Test
    @DisplayName("treats keys that differ only by case as different attempts")
    void isCaseSensitive() {
        assertThat(generator.generate("retail-app", "Key-Mixed-Case-1"))
                .isNotEqualTo(generator.generate("retail-app", "key-mixed-case-1"));
    }

    @ParameterizedTest(name = "clientId=''{0}'' key=''{1}''")
    @CsvSource(value = {
            "NULL,some-key-value",
            "'',some-key-value",
            "'   ',some-key-value",
            "retail-app,NULL",
            "retail-app,''",
            "retail-app,'   '"
    }, nullValues = "NULL")
    @DisplayName("rejects blank inputs instead of producing a meaningless reference")
    void rejectsBlankInputs(String clientId, String idempotencyKey) {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> generator.generate(clientId, idempotencyKey));
    }
}
