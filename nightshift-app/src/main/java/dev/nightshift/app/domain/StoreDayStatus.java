package dev.nightshift.app.domain;

/** What became of a store's delivery for a business day. */
public enum StoreDayStatus {
    /** Not looked at yet. */
    EXPECTED,
    /** All files are there and usable. */
    VALIDATED,
    /** At least one file is missing. */
    LATE,
    /** At least one file is there but cannot be used. */
    QUARANTINED
}
