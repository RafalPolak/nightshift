package dev.nightshift.app.jobs.imports;

import static dev.nightshift.app.Scenario.DAY_1;
import static dev.nightshift.app.Scenario.DAY_2;
import static dev.nightshift.app.Scenario.exitCode;
import static org.assertj.core.api.Assertions.assertThat;

import dev.nightshift.app.IntegrationTest;
import dev.nightshift.app.Scenario;
import dev.nightshift.app.domain.Store;
import dev.nightshift.app.domain.StoreRepository;
import dev.nightshift.app.files.FileType;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.step.StepExecution;
import org.springframework.beans.factory.annotation.Autowired;

/** Stores, products and opening stock from headquarters. */
@IntegrationTest
class MasterDataIT {

    private static final String JOB = "masterDataSyncJob";
    private static final String CHANGED = """
            SELECT sku || ' ' || retail_price || ' ' || active || ' ' || listed_on FROM central.product
            WHERE sku IN ('GRO-0001', 'BOO-0015') ORDER BY sku""";

    @Autowired
    private Scenario scenario;

    @Autowired
    private StoreRepository stores;

    @Autowired
    private MeterRegistry meters;

    @BeforeEach
    void sampleDays() throws IOException {
        scenario.reset().deliver(DAY_1).deliver(DAY_2);
    }

    @Test
    void loadsTheFirstDayWithItsOpeningStock() throws Exception {
        JobExecution execution = scenario.run(JOB, DAY_1);

        assertThat(exitCode(execution)).isEqualTo("COMPLETED");
        assertThat(stores.findActive())
                .extracting(Store::storeId)
                .containsExactly("0001", "0002", "0003", "0004", "0005", "0006");
        assertThat(scenario.query(CHANGED))
                .containsExactly("BOO-0015 6.69 true 2026-12-16", "GRO-0001 7.39 true 2026-12-16");
        assertThat(scenario.query("SELECT DISTINCT business_date || ' ' || variance FROM central.stock_position"))
                .containsExactly("2026-12-15 0");
        assertThat(scenario.query("SELECT count(*) FROM central.stock_position"))
                .containsExactly("720");
        assertThat(scenario.query("SELECT exit_code FROM batch.batch_job_execution"))
                .containsExactly("COMPLETED");
        assertThat(meters.find("spring.batch.step").timers())
                .as("steps that are put together late are measured as well")
                .isNotEmpty();
    }

    @Test
    void deactivatesProductsThatAreNoLongerListed() throws Exception {
        scenario.runAll(DAY_1, JOB);

        JobExecution execution = scenario.run(JOB, DAY_2);

        assertThat(scenario.query(CHANGED))
                .containsExactly("BOO-0015 6.69 false 2026-12-16", "GRO-0001 7.49 true 2026-12-17");
        assertThat(execution.getStepExecutions())
                .filteredOn(step -> step.getStepName().endsWith("openingStock"))
                .singleElement()
                .extracting(step -> step.getExitStatus().getExitCode())
                .isEqualTo("NOOP");
        assertThat(exitCode(execution)).isEqualTo("COMPLETED");
    }

    @Test
    void repeatingAnOldDayDoesNotUndoNewerMasterData() throws Exception {
        scenario.runAll(DAY_1, JOB).runAll(DAY_2, JOB);

        JobExecution rerun = scenario.rerun(JOB, DAY_1, 1);

        assertThat(exitCode(rerun)).isEqualTo("COMPLETED");
        assertThat(scenario.query(CHANGED)).last().isEqualTo("GRO-0001 7.49 true 2026-12-17");
        assertThat(scenario.query("SELECT DISTINCT listed_on::text FROM central.store"))
                .containsExactly("2026-12-17");
        assertThat(scenario.query("SELECT count(*) FROM central.stock_position"))
                .containsExactly("720");
    }

    @Test
    void rejectsImplausibleLinesInEnglish() throws Exception {
        append(
                FileType.STORES,
                "12,Too Short,NORTH,Europe/Berlin,CSV,CSV,true,2011-02-01\n"
                        + "0007,Nowhere,NORTH,Europe/Atlantis,CSV,CSV,true,2011-02-01\n");
        append(
                FileType.PRODUCTS,
                "GRO-0099,Free Sample,Grocery,SUP-0001,1.00,0.00,REDUCED,10,true\n"
                        + "GRO-0098,Gold Bar,Grocery,SUP-0001,1.00,2.00,LUXURY,10,true\n"
                        + "GRO-0097,Loose Tea,Grocery,SUP-0001,0.125,2.00,REDUCED,10,true\n");
        append(FileType.OPENING_STOCK, "0099,GRO-0001,5\n");

        JobExecution execution = scenario.run(JOB, DAY_1);

        assertThat(exitCode(execution)).isEqualTo("COMPLETED_WITH_SKIPS");
        assertThat(scenario.query("SELECT step_name || ' ' || source_position || ' ' || reason FROM ops.reject_record"
                        + " ORDER BY step_name, source_position"))
                .containsExactly(
                        "openingStock 722 CONSTRAINT_VIOLATION",
                        "products 122 INVALID_RETAIL_PRICE",
                        "products 123 INVALID_TAX_CODE",
                        "products 124 INVALID_UNIT_COST",
                        "stores 8 INVALID_STORE_ID",
                        "stores 9 INVALID_TIMEZONE");
        assertThat(scenario.query("SELECT message FROM ops.reject_record WHERE reason = 'INVALID_STORE_ID'"))
                .as("messages are in English although the tests run under a Polish locale")
                .containsExactly("storeId '12' must match \"\\d{4}\"");
        assertThat(stores.findActive()).hasSize(6);
    }

    @Test
    void failsWithoutTheStoreListAndContinuesWhenItArrives() throws Exception {
        Files.delete(scenario.inbox.headquartersFile(FileType.STORES, DAY_1));

        JobExecution failed = scenario.run(JOB, DAY_1);

        assertThat(failed.getStatus()).isEqualTo(BatchStatus.FAILED);
        assertThat(failed.getAllFailureExceptions())
                .anyMatch(e -> e.getMessage().contains("No input file found for step stores on 2026-12-16"));
        scenario.deliver(DAY_1);
        JobExecution restarted = scenario.run(JOB, DAY_1);
        assertThat(restarted.getStatus()).isEqualTo(BatchStatus.COMPLETED);
        assertThat(restarted.getJobInstance().getId())
                .isEqualTo(failed.getJobInstance().getId());
        assertThat(restarted.getStepExecutions())
                .extracting(StepExecution::getStatus)
                .containsOnly(BatchStatus.COMPLETED);
    }

    private void append(FileType type, String lines) throws IOException {
        Files.writeString(scenario.inbox.headquartersFile(type, DAY_1), lines, StandardOpenOption.APPEND);
    }
}
