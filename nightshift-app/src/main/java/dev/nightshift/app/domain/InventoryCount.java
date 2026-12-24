package dev.nightshift.app.domain;

import java.time.LocalDate;

/** An accepted line of a stock count. */
public record InventoryCount(
        LocalDate businessDate,
        String storeId,
        String sku,
        int countedQty,
        int receivedQty,
        int adjustmentQty,
        AdjustmentReason adjustmentReason) {}
