package dev.nightshift.app.domain;

/** What became of a delivered file. */
public enum FileStatus {
    VALID,
    QUARANTINED,
    /** Its content was already accepted before. */
    DUPLICATE,
    /** Imported. */
    PROCESSED
}
