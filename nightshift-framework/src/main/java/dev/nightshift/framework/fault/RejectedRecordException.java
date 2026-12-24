package dev.nightshift.framework.fault;

/** Thrown when one input record cannot be accepted. The record is set aside and the import goes on. */
public class RejectedRecordException extends RuntimeException {

    private final String reason;

    /** @param reason short code used for grouping, for example {@code UNKNOWN_SKU} */
    public RejectedRecordException(String reason, String message) {
        super(message);
        this.reason = reason;
    }

    public String reason() {
        return reason;
    }
}
