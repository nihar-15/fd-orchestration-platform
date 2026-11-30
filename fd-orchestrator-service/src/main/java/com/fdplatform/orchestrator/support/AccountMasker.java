package com.fdplatform.orchestrator.support;

/**
 * Single place where account numbers are reduced to something safe to put in an
 * API response or a log line.
 *
 * <p>Only the final four characters ever survive. Anything shorter than that is
 * fully redacted rather than partially revealed, because on a short identifier
 * "the last four" would be most of the value.
 */
public final class AccountMasker {

    /** Number of trailing characters that remain visible. */
    public static final int VISIBLE_SUFFIX_LENGTH = 4;

    private static final String REDACTED = "****";

    private AccountMasker() {
        // utility class
    }

    /**
     * @param accountNumber raw account number, may be {@code null}
     * @return {@code null} when the input is {@code null} or blank, otherwise a
     *         masked value such as {@code ****7890}
     */
    public static String mask(String accountNumber) {
        if (accountNumber == null) {
            return null;
        }

        String trimmed = accountNumber.trim();
        if (trimmed.isEmpty()) {
            return null;
        }

        if (trimmed.length() <= VISIBLE_SUFFIX_LENGTH) {
            return REDACTED;
        }

        return REDACTED + trimmed.substring(trimmed.length() - VISIBLE_SUFFIX_LENGTH);
    }
}
