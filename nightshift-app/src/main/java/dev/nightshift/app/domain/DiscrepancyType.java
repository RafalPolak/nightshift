package dev.nightshift.app.domain;

/** What a reconciliation has found. */
public enum DiscrepancyType {
    /** Less cash than sold for. */
    CASH_SHORT,
    /** More cash than sold for. */
    CASH_OVER,
    /** Card settlements differ from sales. */
    CARD_MISMATCH,
    /** Redeemed vouchers differ from sales. */
    VOUCHER_MISMATCH,
    /** There are sales, but no takings are reported. */
    MISSING_TENDER,
    /** Takings are reported, but there are no sales. */
    MISSING_SALES,
    /** Less in stock than there should be. */
    SHRINKAGE,
    /** More in stock than there should be. */
    SURPLUS,
    /** An article that should be in stock is missing in the count. */
    NOT_COUNTED,
    /** Stock could not be compared at all, because the store's count or sales are missing. */
    STORE_NOT_RECONCILED
}
