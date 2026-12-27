package dev.nightshift.app.jobs.eod;

import dev.nightshift.app.domain.BusinessDayStatus;
import dev.nightshift.app.domain.StoreDayStatus;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * The result of a business day.
 *
 * @param result the status with which the day is closed
 */
record DaySummary(LocalDate businessDate, BusinessDayStatus result, Totals totals, List<StoreResult> stores) {

    /**
     * Adds up the stores and decides how the day is closed.
     *
     * @param masterDataRejects rejected records from headquarters, which belong to no store
     */
    static DaySummary of(LocalDate date, List<StoreResult> stores, int masterDataRejects) {
        int storesWithProblems = (int) stores.stream()
                .filter(store -> store.delivery() != StoreDayStatus.VALIDATED)
                .count();
        int rejects = masterDataRejects
                + stores.stream().mapToInt(StoreResult::rejects).sum();
        int discrepancies = stores.stream().mapToInt(StoreResult::discrepancies).sum();
        Totals totals = new Totals(
                sum(stores.stream().map(StoreResult::grossAmount).toList()),
                sum(stores.stream().map(StoreResult::taxAmount).toList()),
                stores.stream().mapToInt(StoreResult::transactions).sum(),
                sum(stores.stream().map(StoreResult::shrinkageValue).toList()),
                storesWithProblems,
                rejects,
                discrepancies);
        boolean clean = storesWithProblems == 0 && rejects == 0 && discrepancies == 0;
        return new DaySummary(
                date, clean ? BusinessDayStatus.CLOSED : BusinessDayStatus.CLOSED_WITH_EXCEPTIONS, totals, stores);
    }

    private static BigDecimal sum(List<BigDecimal> amounts) {
        return amounts.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /**
     * @param incompleteDeliveries stores with a missing or unusable file
     * @param rejects records that were set aside, including those from headquarters
     */
    record Totals(
            BigDecimal grossAmount,
            BigDecimal taxAmount,
            int transactions,
            BigDecimal shrinkageValue,
            int incompleteDeliveries,
            int rejects,
            int discrepancies) {}

    /** @param deliveryNote what is wrong with the store's files */
    record StoreResult(
            String storeId,
            String name,
            StoreDayStatus delivery,
            @Nullable String deliveryNote,
            BigDecimal grossAmount,
            BigDecimal taxAmount,
            int transactions,
            BigDecimal averageBasket,
            BigDecimal returnRate,
            BigDecimal shrinkageValue,
            int rejects,
            int discrepancies) {}
}
