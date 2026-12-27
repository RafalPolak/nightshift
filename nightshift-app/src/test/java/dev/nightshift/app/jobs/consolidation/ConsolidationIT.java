package dev.nightshift.app.jobs.consolidation;

import static dev.nightshift.app.Scenario.DAY_1;
import static dev.nightshift.app.Scenario.DAY_2;
import static dev.nightshift.app.Scenario.IMPORTS;
import static dev.nightshift.app.Scenario.INTAKE;
import static dev.nightshift.app.Scenario.RECONCILIATIONS;
import static org.assertj.core.api.Assertions.assertThat;

import dev.nightshift.app.IntegrationTest;
import dev.nightshift.app.Scenario;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.beans.factory.annotation.Autowired;

/** Posting a day: correct figures, safe repetition, and the days that must be refused. */
@IntegrationTest
class ConsolidationIT {

    private static final String JOB = "centralConsolidationJob";

    /** Everything the job writes, as text, to compare two states. */
    private static final String EVERYTHING = """
            SELECT f::text FROM central.daily_sales_fact f UNION ALL SELECT p::text FROM central.stock_position p
            UNION ALL SELECT s::text FROM central.store_day_summary s ORDER BY 1""";

    @Autowired
    private Scenario scenario;

    @BeforeEach
    void bothDaysAreDelivered() throws Exception {
        scenario.reset().deliver(DAY_1).deliver(DAY_2);
    }

    @AfterEach
    void removeTrigger() {
        scenario.sql.execute("DROP TRIGGER IF EXISTS refuse_position ON central.stock_position");
    }

    @Test
    void postsTheCleanDay() throws Exception {
        scenario.post(DAY_1);

        assertThat(scenario.query("SELECT sum(gross_amount) || ' ' || sum(tax_amount) || ' '"
                        + " || sum(quantity_sold - quantity_returned) FROM central.daily_sales_fact"))
                .isEqualTo(scenario.query("SELECT sum(gross_amount) || ' ' || sum(tax_amount) || ' ' || sum(quantity)"
                        + " FROM staging.sales_line"));
        assertThat(
                        scenario.query(
                                "SELECT count(*) || ' ' || sum(abs(variance)) FROM central.stock_position p"
                                        + " JOIN staging.inventory_count c USING (business_date, store_id, sku) WHERE p.quantity = c.counted_qty"))
                .containsExactly("720 0");
        assertThat(scenario.query("SELECT count(*) || ' ' || sum(shrinkage_value) || ' ' || sum(discrepancy_count)"
                        + " FROM central.store_day_summary"))
                .containsExactly("6 0.00 0");
    }

    @Test
    void postsADayWithGaps() throws Exception {
        scenario.post(DAY_1).post(DAY_2);

        assertThat(scenario.query("SELECT store_id || ' ' || sku || ' ' || variance FROM central.stock_position"
                        + " WHERE variance <> 0 ORDER BY 1"))
                .containsExactly("0003 GRO-0001 -10", "0003 GRO-0002 -10", "0003 GRO-0003 -10");
        assertThat(scenario.query("""
                        SELECT count(*) FROM central.stock_position today
                        JOIN central.stock_position before ON before.business_date = today.business_date - 1
                          AND (before.store_id, before.sku) = (today.store_id, today.sku)
                        LEFT JOIN (SELECT store_id, sku, sum(quantity) AS sold FROM staging.sales_line
                                   WHERE business_date = '2026-12-17' GROUP BY 1, 2) s
                          ON (s.store_id, s.sku) = (today.store_id, today.sku)
                        WHERE today.business_date = '2026-12-17' AND today.store_id = '0006'
                          AND today.quantity = before.quantity - coalesce(s.sold, 0)"""))
                .as("without a count, the books of store 0006 are carried on")
                .containsExactly("120");
        assertThat(scenario.query("""
                        SELECT s.store_id || ' ' || s.shrinkage_value || ' ' || s.discrepancy_count
                        FROM central.store_day_summary s WHERE business_date = '2026-12-17' AND discrepancy_count > 0
                        ORDER BY 1"""))
                .containsExactly(
                        "0002 0.00 1",
                        "0003 "
                                + scenario.query("SELECT sum(unit_cost) * 10 FROM central.product"
                                                + " WHERE sku IN ('GRO-0001', 'GRO-0002', 'GRO-0003')")
                                        .getFirst()
                                + " 3",
                        "0004 0.00 "
                                + scenario.query(
                                                "SELECT count(DISTINCT (register_id, tender_type)) FROM staging.sales_line"
                                                        + " WHERE business_date = '2026-12-17' AND store_id = '0004'")
                                        .getFirst(),
                        "0006 0.00 1");
        assertThat(scenario.query(
                        "SELECT DISTINCT average_basket = round((SELECT sum(gross_amount) FROM staging.sales_line l"
                                + " WHERE l.txn_type = 'SALE' AND (l.business_date, l.store_id) = (s.business_date, s.store_id))"
                                + " / transaction_count, 2) FROM central.store_day_summary s"))
                .containsExactly("t");
    }

    @Test
    void repeatingTheJobChangesNothing() throws Exception {
        scenario.post(DAY_1).post(DAY_2);
        List<String> before = scenario.query(EVERYTHING);

        assertThat(scenario.rerun(JOB, DAY_2, 1).getStatus()).isEqualTo(BatchStatus.COMPLETED);

        assertThat(scenario.query(EVERYTHING)).isEqualTo(before);
    }

    @Test
    void continuesAfterTheLastCommittedStockPosition() throws Exception {
        scenario.runAll(DAY_1, INTAKE).runAll(DAY_1, IMPORTS).runAll(DAY_1, RECONCILIATIONS);
        scenario.sql.execute("""
                CREATE OR REPLACE FUNCTION refuse() RETURNS trigger AS $$
                BEGIN
                    IF NEW.store_id = '0006' THEN RAISE EXCEPTION 'simulated defect'; END IF;
                    RETURN NEW;
                END $$ LANGUAGE plpgsql""");
        scenario.sql.execute("CREATE TRIGGER refuse_position BEFORE INSERT ON central.stock_position"
                + " FOR EACH ROW EXECUTE FUNCTION refuse()");

        assertThat(scenario.run(JOB, DAY_1).getStatus()).isEqualTo(BatchStatus.FAILED);
        assertThat(scenario.query("SELECT count(*) FROM central.stock_position WHERE business_date = '2026-12-16'"))
                .containsExactly("500");
        removeTrigger();
        JobExecution restarted = scenario.run(JOB, DAY_1);

        assertThat(restarted.getStatus()).isEqualTo(BatchStatus.COMPLETED);
        assertThat(restarted.getStepExecutions())
                .filteredOn(step -> step.getStepName().endsWith("updateStockPositions"))
                .singleElement()
                .satisfies(step -> assertThat(step.getReadCount()).isEqualTo(220));
        assertThat(scenario.query("SELECT count(*) FROM central.stock_position WHERE business_date = '2026-12-16'"))
                .containsExactly("720");
    }

    @Test
    void refusesADayThatIsNotReconciledInItsPresentForm() throws Exception {
        scenario.runAll(DAY_1, INTAKE).runAll(DAY_1, IMPORTS);
        assertRefused(
                scenario.run(JOB, DAY_1),
                "inventoryReconciliationJob has not completed|salesReconciliationJob has not completed");

        scenario.runAll(DAY_1, RECONCILIATIONS);
        scenario.rerun("salesImportJob", DAY_1, 1);
        assertRefused(scenario.run(JOB, DAY_1), "salesImportJob has run again since salesReconciliationJob");

        for (String reconciliation : RECONCILIATIONS) {
            scenario.rerun(reconciliation, DAY_1, 1);
        }
        assertThat(scenario.run(JOB, DAY_1).getStatus()).isEqualTo(BatchStatus.COMPLETED);
    }

    @Test
    void doesNotEraseADayWhoseImportedDataIsGone() throws Exception {
        scenario.post(DAY_1);
        List<String> before = scenario.query(EVERYTHING);
        scenario.sql.execute("TRUNCATE staging.sales_line, staging.inventory_count");

        assertRefused(scenario.rerun(JOB, DAY_1, 1), "There is no imported data for 2026-12-16");

        assertThat(scenario.query(EVERYTHING)).isEqualTo(before);
    }

    private static void assertRefused(JobExecution execution, String message) {
        assertThat(execution.getStatus()).isEqualTo(BatchStatus.FAILED);
        assertThat(execution.getAllFailureExceptions())
                .anySatisfy(e -> assertThat(e.getMessage()).containsPattern(message));
    }
}
