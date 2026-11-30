package com.fdplatform.orchestrator.support;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class AccountMaskerTest {

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource({
            "501234567890,****7890",
            "FD1235,****1235",
            "12345,****2345",
            "123456789012345678,****5678"
    })
    @DisplayName("keeps only the final four characters")
    void keepsOnlyTheLastFour(String raw, String expected) {
        assertThat(AccountMasker.mask(raw)).isEqualTo(expected);
    }

    @ParameterizedTest(name = "short value ''{0}'' is fully redacted")
    @ValueSource(strings = {"1", "12", "123", "1234"})
    @DisplayName("fully redacts anything four characters or shorter")
    void fullyRedactsShortValues(String raw) {
        // Showing "the last four" of a four character account would show all of
        // it, so these are redacted entirely.
        assertThat(AccountMasker.mask(raw)).isEqualTo("****");
    }

    @Test
    @DisplayName("never echoes any part of the original for short values")
    void shortValuesLeakNothing() {
        assertThat(AccountMasker.mask("1234")).doesNotContain("1", "2", "3", "4");
    }

    @Test
    @DisplayName("returns null for null and blank input")
    void handlesAbsentValues() {
        assertThat(AccountMasker.mask(null)).isNull();
        assertThat(AccountMasker.mask("")).isNull();
        assertThat(AccountMasker.mask("   ")).isNull();
    }

    @Test
    @DisplayName("trims surrounding whitespace before masking")
    void trimsBeforeMasking() {
        assertThat(AccountMasker.mask("  501234567890  ")).isEqualTo("****7890");
    }

    @Test
    @DisplayName("the masked value never contains the original number")
    void maskedValueNeverContainsTheOriginal() {
        String account = "501234567890";

        assertThat(AccountMasker.mask(account)).doesNotContain(account);
        assertThat(AccountMasker.mask(account)).doesNotContain("50123456");
    }
}
