package dev.nightshift.app.jobs.consolidation;

import dev.nightshift.app.domain.StockPosition;
import dev.nightshift.framework.params.BusinessDate;
import org.jspecify.annotations.Nullable;

/**
 * Everything known about an article's stock on a day.
 *
 * @param previousQty stock at the end of the last day before
 * @param countedQty null when the article was not counted; the same goes for deliveries and adjustments
 * @param comparable whether the store's sales are known, so that the expected quantity means something
 */
record StockMovement(
        String storeId,
        String sku,
        int previousQty,
        int soldQty,
        @Nullable Integer countedQty,
        int receivedQty,
        int adjustmentQty,
        boolean comparable) {

    /** What was counted is what is there. Without a count, the books have to do. */
    StockPosition close(BusinessDate date) {
        int expected = previousQty - soldQty + receivedQty + adjustmentQty;
        int closing = countedQty == null ? expected : countedQty;
        int variance = countedQty != null && comparable ? countedQty - expected : 0;
        return new StockPosition(date.value(), storeId, sku, closing, variance);
    }
}
