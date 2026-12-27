package dev.nightshift.app.jobs.recon;

import dev.nightshift.app.config.NightshiftProperties;
import dev.nightshift.app.domain.Discrepancy;
import dev.nightshift.app.domain.DiscrepancyType;
import dev.nightshift.app.domain.ReconType;
import dev.nightshift.app.files.OutboxLayout;
import dev.nightshift.app.jobs.recon.SalesReconciler.RegisterAmount;
import dev.nightshift.app.jobs.recon.StockReconciler.BookStock;
import dev.nightshift.app.jobs.recon.StockReconciler.Count;
import dev.nightshift.app.jobs.recon.StockReconciler.StoreId;
import dev.nightshift.framework.blueprint.BlueprintJobFactory;
import dev.nightshift.framework.blueprint.ExportStep;
import dev.nightshift.framework.blueprint.JobBlueprint;
import dev.nightshift.framework.blueprint.ReconciliationStep;
import dev.nightshift.framework.blueprint.ReconciliationStep.Side;
import dev.nightshift.framework.io.LineFormat;
import dev.nightshift.framework.io.Query;
import dev.nightshift.framework.io.TableWrite;
import dev.nightshift.framework.io.TableWrite.Match;
import dev.nightshift.framework.recon.Tolerance;
import java.math.BigDecimal;
import org.jspecify.annotations.Nullable;
import org.springframework.batch.core.job.Job;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Jobs 6 and 7: compare sales with takings, and expected with counted stock. Both use the same generic step with other
 * types, store what they find in {@code central.recon_discrepancy} and publish it as a CSV file.
 */
@Configuration(proxyBeanMethods = false)
class ReconciliationJobs {

    /** What each register should have taken in, by means of payment. */
    private static final String SALES = """
            SELECT store_id, register_id, tender_type, sum(gross_amount) AS amount
            FROM staging.sales_line
            WHERE business_date = :businessDate
            GROUP BY store_id, register_id, tender_type
            ORDER BY store_id, register_id, tender_type""";

    /** What each register has reported. The keys and their order must be the same as above. */
    private static final String TAKINGS = """
            SELECT store_id, register_id, tender_type, amount
            FROM staging.tender
            WHERE business_date = :businessDate
            ORDER BY store_id, register_id, tender_type""";

    /** The latest known stock counts, because a store may have been closed the day before. */
    private static final String BOOK_STOCK = """
            SELECT store_id, sku, coalesce(p.quantity, 0) - coalesce(s.quantity, 0) AS quantity
            FROM (SELECT DISTINCT ON (store_id, sku) store_id, sku, quantity
                  FROM central.stock_position
                  WHERE business_date < :businessDate
                  ORDER BY store_id, sku, business_date DESC) p
            FULL JOIN (SELECT store_id, sku, sum(quantity) AS quantity
                       FROM staging.sales_line
                       WHERE business_date = :businessDate
                       GROUP BY store_id, sku) s USING (store_id, sku)
            WHERE store_id IN (SELECT store_id FROM ops.comparable_store WHERE business_date = :businessDate)
            ORDER BY store_id, sku""";

    /** What was counted, with everything that has changed the stock apart from sales. */
    private static final String COUNTS = """
            SELECT store_id, sku, c.counted_qty, c.received_qty, c.adjustment_qty, p.unit_cost
            FROM staging.inventory_count c
            JOIN central.product p USING (sku)
            WHERE c.business_date = :businessDate
              AND store_id IN (SELECT store_id FROM ops.comparable_store WHERE business_date = :businessDate)
            ORDER BY store_id, sku""";

    /** All stores of the day. Together with the next query, it finds those that cannot be compared. */
    private static final String EXPECTED_STORES =
            "SELECT store_id FROM ops.store_day_status WHERE business_date = :businessDate ORDER BY store_id";

    private static final String COMPARABLE_STORES =
            "SELECT store_id FROM ops.comparable_store WHERE business_date = :businessDate ORDER BY store_id";

    private final BlueprintJobFactory jobs;
    private final OutboxLayout outbox;
    private final NightshiftProperties.Reconciliation settings;

    ReconciliationJobs(BlueprintJobFactory jobs, OutboxLayout outbox, NightshiftProperties properties) {
        this.jobs = jobs;
        this.outbox = outbox;
        this.settings = properties.reconciliation();
    }

    @Bean
    Job salesReconciliationJob() {
        return jobs.create(new JobBlueprint(
                "salesReconciliationJob",
                "Sales against takings for each register and means of payment",
                new ReconciliationStep<>(
                        "reconcile",
                        new Side<>(Query.of(SALES, RegisterAmount.class), RegisterAmount::key),
                        new Side<>(Query.of(TAKINGS, RegisterAmount.class), RegisterAmount::key),
                        new SalesReconciler(Tolerance.absolute(settings.cashTolerance())),
                        TableWrite.insert("central.recon_discrepancy", Discrepancy.class)
                                .replacing(Match.date("business_date"), Match.value("recon_type", "SALES"))),
                report(ReconType.SALES)));
    }

    /** The first step removes all findings of an earlier run, the second one only those it is about to write. */
    @Bean
    Job inventoryReconciliationJob() {
        return jobs.create(new JobBlueprint(
                "inventoryReconciliationJob",
                "Expected against counted stock for each article of each store",
                new ReconciliationStep<>(
                        "reconcile",
                        new Side<>(Query.of(BOOK_STOCK, BookStock.class), BookStock::key),
                        new Side<>(Query.of(COUNTS, Count.class), Count::key),
                        new StockReconciler(Tolerance.percent(settings.stockTolerancePercent())),
                        TableWrite.insert("central.recon_discrepancy", Discrepancy.class)
                                .replacing(Match.date("business_date"), Match.value("recon_type", "INVENTORY"))),
                new ReconciliationStep<>(
                        "findStoresWithoutComparison",
                        new Side<>(Query.of(EXPECTED_STORES, StoreId.class), StoreId::storeId),
                        new Side<>(Query.of(COMPARABLE_STORES, StoreId.class), StoreId::storeId),
                        StockReconciler::reconcileStore,
                        TableWrite.insert("central.recon_discrepancy", Discrepancy.class)
                                .replacing(
                                        Match.date("business_date"),
                                        Match.value("recon_type", "INVENTORY"),
                                        Match.value("discrepancy_type", "STORE_NOT_RECONCILED"))),
                report(ReconType.INVENTORY)));
    }

    /**
     * Always writes a file. If there are no findings, it contains only the header, which says more than a missing file.
     */
    private ExportStep<ReportLine> report(ReconType type) {
        return ExportStep.of(
                "publishReport",
                Query.of("""
                        SELECT store_id, item_key, discrepancy_type, expected, actual,
                               actual - expected AS difference, value_at_cost
                        FROM central.recon_discrepancy
                        WHERE business_date = :businessDate AND recon_type = '%s'
                        ORDER BY store_id, item_key""".replace("%s", type.name()), ReportLine.class),
                LineFormat.csv(ReportLine.class),
                run -> outbox.file("RECON_" + type, run.businessDate(), "csv"));
    }

    /** A line of the report. */
    record ReportLine(
            String storeId,
            String itemKey,
            DiscrepancyType discrepancyType,
            @Nullable BigDecimal expected,
            @Nullable BigDecimal actual,
            @Nullable BigDecimal difference,
            @Nullable BigDecimal valueAtCost) {}
}
