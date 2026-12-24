package dev.nightshift.app.files;

/** The files of a business day. */
public enum FileType {
    /** Headquarters: all stores. */
    STORES,
    /** Headquarters: the complete product catalogue. */
    PRODUCTS,
    /** Headquarters: stock before the first day that is processed. */
    OPENING_STOCK,
    /** Store: names and checksums of the store's other files. */
    MANIFEST,
    /** Store: the lines of all till transactions. */
    SALES,
    /** Store: the stock count. */
    INVENTORY,
    /** Store: takings per till and means of payment. */
    TENDER
}
