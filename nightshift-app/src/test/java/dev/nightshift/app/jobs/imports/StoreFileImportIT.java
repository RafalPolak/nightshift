package dev.nightshift.app.jobs.imports;

import static dev.nightshift.app.Scenario.DAY_1;
import static dev.nightshift.app.Scenario.DAY_2;
import static dev.nightshift.app.Scenario.exitCode;
import static org.assertj.core.api.Assertions.assertThat;

import dev.nightshift.app.IntegrationTest;
import dev.nightshift.app.Scenario;
import dev.nightshift.app.files.FileType;
import dev.nightshift.app.files.JsonDocuments;
import dev.nightshift.app.files.Manifest;
import dev.nightshift.framework.io.Checksums;
import dev.nightshift.framework.observability.FailureReasons;
import dev.nightshift.framework.params.BusinessDate;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.beans.factory.annotation.Autowired;

/** The three imports of store files, checked against a second calculation in SQL. */
@IntegrationTest
class StoreFileImportIT {

    private static final String[] IMPORTS = {"salesImportJob", "inventoryImportJob", "tenderImportJob"};

    /** Compares takings with sales, independent of the job that will do the same later. */
    private static final String SALES_DIFFERENCES = """
            SELECT concat_ws(' ', store_id, register_id, tender_type, coalesce(t.amount, 0) - coalesce(s.amount, 0))
            FROM (SELECT business_date, store_id, register_id, tender_type, sum(gross_amount) AS amount
                  FROM staging.sales_line GROUP BY 1, 2, 3, 4) s
            FULL JOIN staging.tender t USING (business_date, store_id, register_id, tender_type)
            WHERE business_date = ?::date
              AND abs(coalesce(t.amount, 0) - coalesce(s.amount, 0)) > CASE tender_type WHEN 'CASH' THEN 0.50 ELSE 0 END
              AND EXISTS (SELECT 1 FROM staging.tender d
                          WHERE d.business_date = ?::date AND d.store_id = coalesce(t.store_id, s.store_id))
            ORDER BY 1""";

    /** Compares the count with the stock of the day before plus everything that happened since. */
    private static final String STOCK_DIFFERENCES = """
            SELECT c.store_id || ' ' || c.sku || ' '
                || c.counted_qty - (b.quantity + c.received_qty + c.adjustment_qty - coalesce(s.quantity, 0))
            FROM staging.inventory_count c
            JOIN (SELECT business_date + 1 AS business_date, store_id, sku, quantity FROM central.stock_position
                  UNION ALL
                  SELECT business_date + 1, store_id, sku, counted_qty FROM staging.inventory_count) b
              ON (b.business_date, b.store_id, b.sku) = (c.business_date, c.store_id, c.sku)
            LEFT JOIN (SELECT business_date, store_id, sku, sum(quantity) AS quantity FROM staging.sales_line GROUP BY 1, 2, 3) s
              ON (s.business_date, s.store_id, s.sku) = (c.business_date, c.store_id, c.sku)
            WHERE c.business_date = ?::date
              AND c.counted_qty <> b.quantity + c.received_qty + c.adjustment_qty - coalesce(s.quantity, 0)
            ORDER BY 1""";

    private static final String REJECTS =
            "SELECT file_key || ' ' || source_position || ' ' || reason FROM ops.reject_record ORDER BY file_key, source_position";

    @Autowired
    private Scenario scenario;

    @BeforeEach
    void firstDayIsImported() throws Exception {
        scenario.reset().deliver(DAY_1).deliver(DAY_2).runAll(DAY_1, "masterDataSyncJob", "storeFileIntakeJob");
    }

    @Test
    void theCleanDayIsImportedCompletely() throws Exception {
        for (String job : IMPORTS) {
            assertThat(exitCode(scenario.run(job, DAY_1))).as(job).isEqualTo("COMPLETED");
        }

        assertThat(scenario.query(
                        "SELECT store_id || ' ' || count(*) FROM staging.sales_line GROUP BY store_id ORDER BY 1"))
                .isEqualTo(acceptedSalesLines(DAY_1));
        assertThat(scenario.query("SELECT count(*) FROM staging.inventory_count"))
                .containsExactly("720");
        assertThat(scenario.query(REJECTS)).isEmpty();
        assertThat(scenario.query(SALES_DIFFERENCES, "2026-12-16", "2026-12-16"))
                .isEmpty();
        assertThat(scenario.query(STOCK_DIFFERENCES, "2026-12-16")).isEmpty();
        assertThat(scenario.query("SELECT DISTINCT status FROM ops.file_registry"))
                .containsExactly("PROCESSED");
    }

    @Test
    void theSecondDayShowsExactlyThePlantedDefects() throws Exception {
        scenario.runAll(DAY_1, IMPORTS).runAll(DAY_2, "masterDataSyncJob", "storeFileIntakeJob");

        assertThat(exitCode(scenario.run("salesImportJob", DAY_2))).isEqualTo("COMPLETED_WITH_SKIPS");
        assertThat(exitCode(scenario.run("inventoryImportJob", DAY_2))).isEqualTo("COMPLETED");
        assertThat(exitCode(scenario.run("tenderImportJob", DAY_2))).isEqualTo("COMPLETED");

        assertThat(scenario.query(REJECTS))
                .containsExactly(
                        "0001 79 INVALID_UNIT_PRICE",
                        "0001 158 INVALID_QUANTITY",
                        "0001 237 MALFORMED_LINE",
                        "0001 316 UNKNOWN_SKU",
                        "0001 395 MALFORMED_LINE",
                        "0001 474 INVALID_TXN_ID",
                        "0001 553 INVALID_TIMESTAMP",
                        "0001 632 INVALID_TENDER_TYPE",
                        "0002 141 UNKNOWN_SKU",
                        "0002 282 INVALID_QUANTITY",
                        "0002 423 INVALID_TAX_CODE",
                        "0002 564 DUPLICATE_RECORD");
        assertThat(scenario.query(SALES_DIFFERENCES, "2026-12-17", "2026-12-17"))
                .singleElement()
                .asString()
                .startsWith("0002 R02 CASH -37.");
        assertThat(scenario.query(STOCK_DIFFERENCES, "2026-12-17"))
                .containsExactly("0003 GRO-0001 -10", "0003 GRO-0002 -10", "0003 GRO-0003 -10");
        assertThat(
                        scenario.query(
                                "SELECT DISTINCT store_id FROM staging.inventory_count WHERE business_date = '2026-12-17' ORDER BY 1"))
                .containsExactly("0001", "0002", "0003", "0004", "0005");
        assertThat(scenario.query(
                        "SELECT DISTINCT store_id FROM staging.tender WHERE business_date = '2026-12-17' ORDER BY 1"))
                .containsExactly("0001", "0002", "0003", "0005", "0006");
    }

    @Test
    void nothingIsImportedThatTheIntakeHasNotApproved() throws Exception {
        for (String job : IMPORTS) {
            assertThat(exitCode(scenario.run(job, DAY_2))).as(job).isEqualTo("COMPLETED");
        }

        assertThat(scenario.query("SELECT count(*) FROM staging.sales_line")).containsExactly("0");
    }

    @Test
    void aCorrectedFileReplacesTheEarlierOne() throws Exception {
        scenario.runAll(DAY_2, "masterDataSyncJob", "storeFileIntakeJob", "salesImportJob");
        List<String> before = scenario.query(
                "SELECT store_id || ' ' || count(*) || ' ' || sum(gross_amount) FROM staging.sales_line GROUP BY store_id ORDER BY 1");

        rewriteSales("0001", DAY_2, lines -> {
            List<String> corrected = new ArrayList<>(lines);
            // Without the bad lines, and without the last regular one.
            for (int position : List.of(632, 553, 474, 395, 316, 237, 158, 79)) {
                corrected.remove(position - 1);
            }
            corrected.removeLast();
            return corrected;
        });
        scenario.rerun("storeFileIntakeJob", DAY_2, 1);
        JobExecution rerun = scenario.rerun("salesImportJob", DAY_2, 1);

        assertThat(rerun.getStatus()).isEqualTo(BatchStatus.COMPLETED);
        List<String> after = scenario.query(
                "SELECT store_id || ' ' || count(*) || ' ' || sum(gross_amount) FROM staging.sales_line GROUP BY store_id ORDER BY 1");
        assertThat(after.subList(1, 6)).isEqualTo(before.subList(1, 6));
        assertThat(count(after.getFirst())).isBetween(count(before.getFirst()) - 1, count(before.getFirst()));
        assertThat(scenario.query(REJECTS)).hasSize(4).allMatch(reject -> reject.startsWith("0002"));
    }

    @Test
    void oneUnusableFileDoesNotStopTheOtherStores() throws Exception {
        rewriteSales("0003", DAY_1, lines -> {
            List<String> broken = new ArrayList<>(lines);
            broken.replaceAll(line -> line.replace(",SALE,", ",GIFT,"));
            return broken;
        });
        scenario.rerun("storeFileIntakeJob", DAY_1, 1);

        JobExecution execution = scenario.run("salesImportJob", DAY_1);

        assertThat(execution.getStatus()).isEqualTo(BatchStatus.FAILED);
        assertThat(execution.getStepExecutions())
                .filteredOn(step -> step.getStatus() == BatchStatus.FAILED)
                .extracting(step -> step.getStepName())
                .containsExactlyInAnyOrder("salesImportJob.load", "salesImportJob.load:0003");
        assertThat(scenario.query("SELECT DISTINCT store_id FROM staging.sales_line ORDER BY 1"))
                .containsExactly("0001", "0002", "0004", "0005", "0006");
        assertThat(scenario.query("SELECT DISTINCT status FROM ops.file_registry WHERE file_type = 'SALES'"))
                .containsExactly("VALID");
    }

    @Test
    void aFileThatWasReplacedAfterItsCheckIsNotImported() throws Exception {
        rewriteSales("0003", DAY_1, lines -> lines.subList(0, 300));

        JobExecution execution = scenario.run("salesImportJob", DAY_1);

        assertThat(execution.getStatus()).isEqualTo(BatchStatus.FAILED);
        assertThat(FailureReasons.of(execution))
                .startsWith("load: 0003: SALES_0003_20261216.csv has changed since it was approved.");
        assertThat(scenario.query("SELECT DISTINCT store_id FROM staging.sales_line ORDER BY 1"))
                .containsExactly("0001", "0002", "0004", "0005", "0006");
    }

    private interface Change {
        List<String> apply(List<String> lines);
    }

    /** Changes a sales file and announces it correctly, as a store would when it sends a new version. */
    private void rewriteSales(String store, BusinessDate date, Change change) throws IOException {
        Path file = scenario.inbox.storeFile(FileType.SALES, store, date, "csv");
        List<String> lines = change.apply(Files.readAllLines(file));
        Files.writeString(file, String.join("\n", lines) + "\n");
        Path manifestFile = scenario.inbox.storeFile(FileType.MANIFEST, store, date, "json");
        Manifest manifest = JsonDocuments.read(manifestFile, Manifest.class);
        List<Manifest.Entry> entries = new ArrayList<>(manifest.files());
        entries.replaceAll(entry -> entry.name().equals(file.getFileName().toString())
                ? new Manifest.Entry(entry.type(), entry.name(), Checksums.sha256(file), lines.size() - 1)
                : entry);
        Files.writeString(
                manifestFile,
                JsonDocuments.write(
                        new Manifest(manifest.storeId(), manifest.businessDate(), manifest.generatedAt(), entries)));
    }

    /** Counts the lines that are not voided, without using any of the code under test. */
    private List<String> acceptedSalesLines(BusinessDate date) throws IOException {
        List<String> counts = new ArrayList<>();
        for (String store : List.of("0001", "0002", "0003", "0004", "0005", "0006")) {
            Path file = scenario.inbox.storeFile(FileType.SALES, store, date, store.equals("0005") ? "dat" : "csv");
            long count = Files.readAllLines(file).stream()
                    .filter(line -> line.startsWith(store) && !line.contains("VOID"))
                    .count();
            counts.add(store + " " + count);
        }
        return counts;
    }

    private static int count(String row) {
        return Integer.parseInt(row.split(" ")[1]);
    }
}
