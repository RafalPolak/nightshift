package dev.nightshift.app.jobs.recon;

import dev.nightshift.app.domain.Discrepancy;
import dev.nightshift.app.domain.DiscrepancyType;
import dev.nightshift.app.domain.ReconType;
import dev.nightshift.app.jobs.recon.StockReconciler.BookStock;
import dev.nightshift.app.jobs.recon.StockReconciler.Count;
import dev.nightshift.app.jobs.recon.StockReconciler.Key;
import dev.nightshift.framework.params.RunContext;
import dev.nightshift.framework.recon.Reconciler;
import dev.nightshift.framework.recon.Tolerance;
import java.math.BigDecimal;
import java.util.Comparator;
import org.jspecify.annotations.Nullable;

/** Compares the stock there should be with what was counted. */
final class StockReconciler implements Reconciler<Key, BookStock, Count, Discrepancy> {

    /** Stock at the end of the day before, minus what was sold since. */
    record BookStock(String storeId, String sku, int quantity) {

        Key key() {
            return new Key(storeId, sku);
        }
    }

    /** A counted article, and what was received and corrected on that day. */
    record Count(String storeId, String sku, int countedQty, int receivedQty, int adjustmentQty, BigDecimal unitCost) {

        Key key() {
            return new Key(storeId, sku);
        }
    }

    /** An article in a store. */
    record Key(String storeId, String sku) implements Comparable<Key> {

        private static final Comparator<Key> ORDER =
                Comparator.comparing(Key::storeId).thenComparing(Key::sku);

        @Override
        public int compareTo(Key other) {
            return ORDER.compare(this, other);
        }
    }

    /** A store that is expected to deliver, or one whose stock can be compared. */
    record StoreId(String storeId) {}

    private final Tolerance tolerance;

    StockReconciler(Tolerance tolerance) {
        this.tolerance = tolerance;
    }

    @Override
    public @Nullable Discrepancy reconcile(Key key, @Nullable BookStock book, @Nullable Count count, RunContext run) {
        int inBooks = book == null ? 0 : book.quantity();
        if (count == null) {
            return inBooks == 0
                    ? null
                    : discrepancy(
                            run,
                            key.storeId(),
                            key.sku(),
                            DiscrepancyType.NOT_COUNTED,
                            BigDecimal.valueOf(inBooks),
                            null,
                            null);
        }
        BigDecimal expected = BigDecimal.valueOf((long) inBooks + count.receivedQty() + count.adjustmentQty());
        BigDecimal counted = BigDecimal.valueOf(count.countedQty());
        if (tolerance.accepts(expected, counted)) {
            return null;
        }
        BigDecimal difference = counted.subtract(expected);
        return discrepancy(
                run,
                key.storeId(),
                key.sku(),
                difference.signum() < 0 ? DiscrepancyType.SHRINKAGE : DiscrepancyType.SURPLUS,
                expected,
                counted,
                difference.multiply(count.unitCost()));
    }

    /** One finding per store is enough when nothing of it can be compared. */
    static @Nullable Discrepancy reconcileStore(
            String storeId, @Nullable StoreId expected, @Nullable StoreId comparable, RunContext run) {
        return comparable != null
                ? null
                : discrepancy(run, storeId, "ALL", DiscrepancyType.STORE_NOT_RECONCILED, null, null, null);
    }

    private static Discrepancy discrepancy(
            RunContext run,
            String storeId,
            String itemKey,
            DiscrepancyType type,
            @Nullable BigDecimal expected,
            @Nullable BigDecimal actual,
            @Nullable BigDecimal valueAtCost) {
        return new Discrepancy(
                run.businessDate().value(), ReconType.INVENTORY, storeId, itemKey, type, expected, actual, valueAtCost);
    }
}
