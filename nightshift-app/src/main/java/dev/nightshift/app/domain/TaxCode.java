package dev.nightshift.app.domain;

/** Tax class of a product. The rates are kept in the table {@code central.tax_code}. */
public enum TaxCode {
    STANDARD,
    REDUCED,
    ZERO
}
