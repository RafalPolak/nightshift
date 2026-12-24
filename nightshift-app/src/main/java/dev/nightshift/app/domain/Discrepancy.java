package dev.nightshift.app.domain;

import java.math.BigDecimal;
import java.time.LocalDate;
import org.jspecify.annotations.Nullable;

/**
 * A difference found by a reconciliation.
 *
 * @param itemKey register and means of payment for sales, article for stock, {@code ALL} for a whole store
 * @param expected amount or quantity there should be
 * @param actual amount or quantity there is
 * @param valueAtCost difference in stock at purchase price, negative for losses
 */
public record Discrepancy(
        LocalDate businessDate,
        ReconType reconType,
        String storeId,
        String itemKey,
        DiscrepancyType discrepancyType,
        @Nullable BigDecimal expected,
        @Nullable BigDecimal actual,
        @Nullable BigDecimal valueAtCost) {}
