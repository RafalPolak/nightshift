package dev.nightshift.app.jobs;

import static dev.nightshift.app.Scenario.DAY_1;
import static dev.nightshift.app.Scenario.DAY_2;
import static org.assertj.core.api.Assertions.assertThat;

import dev.nightshift.app.IntegrationTest;
import dev.nightshift.app.Scenario;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Interrupts every job at the least convenient moment: all records are processed and committed, but the steps are not
 * recorded as completed yet. Continuing must neither fail nor change anything.
 */
@IntegrationTest
class InterruptedAtTheEndIT {

    private static final List<String> JOBS = List.of(
            "masterDataSyncJob",
            "storeFileIntakeJob",
            "salesImportJob",
            "inventoryImportJob",
            "tenderImportJob",
            "salesReconciliationJob",
            "inventoryReconciliationJob",
            "centralConsolidationJob",
            "financeExportJob");

    /** Everything the jobs write, apart from what tells when they ran. */
    private static final String RESULTS = """
            SELECT 'store ' || t::text FROM central.store t
            UNION ALL SELECT 'product ' || t::text FROM central.product t
            UNION ALL SELECT 'stock ' || t::text FROM central.stock_position t
            UNION ALL SELECT 'delivery ' || t::text FROM ops.store_day_status t
            UNION ALL SELECT 'file ' || concat_ws(' ', business_date, file_name, sha256) FROM ops.file_registry
            UNION ALL SELECT 'reject ' || concat_ws(' ', business_date, source_file, source_position, reason) FROM ops.reject_record
            UNION ALL SELECT 'sale ' || t::text FROM staging.sales_line t
            UNION ALL SELECT 'count ' || t::text FROM staging.inventory_count t
            UNION ALL SELECT 'tender ' || t::text FROM staging.tender t
            UNION ALL SELECT 'discrepancy ' || t::text FROM central.recon_discrepancy t
            UNION ALL SELECT 'fact ' || t::text FROM central.daily_sales_fact t
            UNION ALL SELECT 'summary ' || t::text FROM central.store_day_summary t
            ORDER BY 1""";

    @Autowired
    private Scenario scenario;

    @Test
    void everyJobCanBeContinued() throws Exception {
        scenario.reset().deliver(DAY_1).deliver(DAY_2);
        for (String job : JOBS) {
            scenario.runAll(DAY_1, job);
        }

        for (String job : JOBS) {
            scenario.runAll(DAY_2, job);
            List<String> results = scenario.query(RESULTS);
            Map<String, String> files = outputs();
            interrupt();

            JobExecution continued = scenario.run(job, DAY_2);

            assertThat(continued.getStatus().isUnsuccessful())
                    .as("%s %s", job, continued.getAllFailureExceptions())
                    .isFalse();
            assertThat(scenario.query(RESULTS)).as(job).isEqualTo(results);
            assertThat(outputs()).as(job).isEqualTo(files);
        }
    }

    /** Records the latest job and all of its steps as failed. Their checkpoints stay as they are. */
    private void interrupt() {
        String latest = "(SELECT max(job_execution_id) FROM batch.batch_job_execution)";
        int steps = scenario.sql.update("UPDATE batch.batch_step_execution SET status = 'FAILED', exit_code = 'FAILED'"
                + " WHERE job_execution_id = " + latest);
        assertThat(steps).isPositive();
        scenario.sql.update("UPDATE batch.batch_job_execution SET status = 'FAILED', exit_code = 'FAILED'"
                + " WHERE job_execution_id = " + latest);
    }

    private Map<String, String> outputs() throws Exception {
        Map<String, String> outputs = new TreeMap<>();
        for (String file : scenario.filesIn(scenario.data.resolve("outbox"))) {
            outputs.put(file, Files.readString(scenario.outbox(file)));
        }
        return outputs;
    }
}
