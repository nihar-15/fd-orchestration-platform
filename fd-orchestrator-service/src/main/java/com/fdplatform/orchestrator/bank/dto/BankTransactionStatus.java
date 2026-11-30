package com.fdplatform.orchestrator.bank.dto;

/** The terminal outcomes the bank is contractually allowed to report. */
public enum BankTransactionStatus {

    /** Fixed deposit was created. */
    SUCCESS,

    /** The bank processed the request and rejected it for a business reason. */
    FAILED;

    /**
     * @param raw status string straight off the wire
     * @return the matching enum constant, or {@code null} when the bank sent
     *         something outside the agreed contract
     */
    public static BankTransactionStatus fromWire(String raw) {
        if (raw == null) {
            return null;
        }
        for (BankTransactionStatus status : values()) {
            if (status.name().equalsIgnoreCase(raw.trim())) {
                return status;
            }
        }
        return null;
    }
}
