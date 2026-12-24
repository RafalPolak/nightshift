package dev.nightshift.app.domain;

/** Kind of a till transaction. Voided ones were cancelled at the till and do not count. */
public enum TxnType {
    SALE,
    RETURN,
    VOID
}
