package dev.nightshift.app.domain;

import java.time.LocalDate;

/**
 * Stock of an article in a store at the end of a business date.
 *
 * @param variance counted minus expected quantity
 */
public record StockPosition(LocalDate businessDate, String storeId, String sku, int quantity, int variance) {}
