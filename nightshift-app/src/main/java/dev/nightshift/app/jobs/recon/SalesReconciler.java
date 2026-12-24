package dev.nightshift.app.jobs.recon;

import dev.nightshift.app.domain.Discrepancy;
import dev.nightshift.app.domain.DiscrepancyType;
import dev.nightshift.app.domain.ReconType;
import dev.nightshift.app.domain.TenderType;
import dev.nightshift.app.jobs.recon.SalesReconciler.Key;
import dev.nightshift.app.jobs.recon.SalesReconciler.RegisterAmount;
import dev.nightshift.framework.params.RunContext;
import dev.nightshift.framework.recon.Reconciler;
import dev.nightshift.framework.recon.Tolerance;
import java.math.BigDecimal;
import java.util.Comparator;
import org.jspecify.annotations.Nullable;

/** Compares what a register has sold with what was paid. Only cash may differ a little. */
final class SalesReconciler implements Reconciler<Key, RegisterAmount, RegisterAmount, Discrepancy> {

    /** A register's sales or takings for one means of payment. */
    record RegisterAmount(String storeId, String registerId, TenderType tenderType, BigDecimal amount) {

        Key key() {
            return new Key(storeId, registerId, tenderType);
        }
    }

    /** Sorted by the names of the payment types, as the database does, and not by their order in the enum. */
    record Key(String storeId, String registerId, TenderType tenderType) implements Comparable<Key> {

        private static final Comparator<Key> ORDER = Comparator.comparing(Key::storeId)
                .thenComparing(Key::registerId)
                .thenComparing(key -> key.tenderType().name());

        @Override
        public int compareTo(Key other) {
            return ORDER.compare(this, other);
        }
    }

    private final Tolerance cashTolerance;

    SalesReconciler(Tolerance cashTolerance) {
        this.cashTolerance = cashTolerance;
    }

    @Override
    public @Nullable Discrepancy reconcile(
            Key key, @Nullable RegisterAmount sales, @Nullable RegisterAmount tender, RunContext run) {
        BigDecimal expected = sales == null ? null : sales.amount();
        BigDecimal actual = tender == null ? null : tender.amount();
        DiscrepancyType type = compare(key.tenderType(), expected, actual);
        return type == null
                ? null
                : new Discrepancy(
                        run.businessDate().value(),
                        ReconType.SALES,
                        key.storeId(),
                        key.registerId() + "/" + key.tenderType(),
                        type,
                        expected,
                        actual,
                        null);
    }

    private @Nullable DiscrepancyType compare(
            TenderType type, @Nullable BigDecimal expected, @Nullable BigDecimal actual) {
        // Sales that were all returned leave nothing to be paid, so a missing side is no difference then.
        if (actual == null) {
            return expected == null || expected.signum() == 0 ? null : DiscrepancyType.MISSING_TENDER;
        }
        if (expected == null) {
            return actual.signum() == 0 ? null : DiscrepancyType.MISSING_SALES;
        }
        return switch (type) {
            case CASH -> {
                if (cashTolerance.accepts(expected, actual)) {
                    yield null;
                }
                yield actual.compareTo(expected) < 0 ? DiscrepancyType.CASH_SHORT : DiscrepancyType.CASH_OVER;
            }
            case CARD -> actual.compareTo(expected) == 0 ? null : DiscrepancyType.CARD_MISMATCH;
            case VOUCHER -> actual.compareTo(expected) == 0 ? null : DiscrepancyType.VOUCHER_MISMATCH;
        };
    }
}
