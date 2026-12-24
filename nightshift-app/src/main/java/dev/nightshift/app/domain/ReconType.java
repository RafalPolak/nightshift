package dev.nightshift.app.domain;

/** The two reconciliations of a day. */
public enum ReconType {
    /** Sales against takings. */
    SALES,
    /** Expected stock against counted stock. */
    INVENTORY
}
