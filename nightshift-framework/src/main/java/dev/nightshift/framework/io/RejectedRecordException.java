package dev.nightshift.framework.io;

/** Thrown when one input record cannot be accepted. The record is set aside with its reason, and the import goes on. */
public class RejectedRecordException extends RuntimeException {

    private final String reason;

    /** @param reason short code used for grouping, for example {@code UNKNOWN_SKU} */
    public RejectedRecordException(String reason, String message) {
        super(message);
        this.reason = reason;
    }

    /** The short code under which rejects of the same kind are counted. */
    public String reason() {
        return reason;
    }
}
