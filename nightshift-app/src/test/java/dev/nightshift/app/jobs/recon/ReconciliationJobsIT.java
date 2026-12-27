package dev.nightshift.app.jobs.recon;

import static dev.nightshift.app.Scenario.DAY_1;
import static dev.nightshift.app.Scenario.DAY_2;
import static dev.nightshift.app.Scenario.IMPORTS;
import static dev.nightshift.app.Scenario.INTAKE;
import static dev.nightshift.app.Scenario.exitCode;
import static dev.nightshift.app.Scenario.expected;
import static org.assertj.core.api.Assertions.assertThat;

import dev.nightshift.app.IntegrationTest;
import dev.nightshift.app.Scenario;
import dev.nightshift.app.files.FileType;
import dev.nightshift.app.files.JsonDocuments;
import dev.nightshift.app.files.Manifest;
import dev.nightshift.framework.io.Checksums;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** Both reconciliations with the sample days. */
@IntegrationTest
class ReconciliationJobsIT {

    private static final String FINDINGS = "SELECT concat_ws(' ', recon_type, store_id, item_key, discrepancy_type)"
            + " FROM central.recon_discrepancy WHERE business_date = '2026-12-17' ORDER BY 1";

    @Autowired
    private Scenario scenario;

    @BeforeEach
    void firstDayIsPosted() throws Exception {
        scenario.reset().deliver(DAY_1).deliver(DAY_2).post(DAY_1);
    }

    @Test
    void theCleanDayHasNoDifferences() throws Exception {
        assertThat(scenario.query("SELECT count(*) FROM central.recon_discrepancy"))
                .containsExactly("0");
        assertThat(scenario.outbox("2026-12-16/RECON_SALES_20261216.csv"))
                .hasContent("storeId,itemKey,discrepancyType,expected,actual,difference,valueAtCost");
        assertThat(scenario.query(
                        "SELECT DISTINCT e.exit_code FROM batch.batch_job_execution e JOIN batch.batch_job_instance i"
                                + " USING (job_instance_id) WHERE i.job_name LIKE '%ReconciliationJob'"))
                .containsExactly("COMPLETED");
    }

    @Test
    void theSecondDayShowsThePlantedDefects() throws Exception {
        scenario.runAll(DAY_2, INTAKE).runAll(DAY_2, IMPORTS);

        assertThat(exitCode(scenario.run("salesReconciliationJob", DAY_2))).isEqualTo("COMPLETED_WITH_DISCREPANCIES");
        assertThat(exitCode(scenario.run("inventoryReconciliationJob", DAY_2)))
                .isEqualTo("COMPLETED_WITH_DISCREPANCIES");

        assertThat(scenario.outbox("2026-12-17/RECON_SALES_20261217.csv"))
                .hasSameTextualContentAs(expected("2026-12-17/RECON_SALES_20261217.csv"));
        assertThat(scenario.outbox("2026-12-17/RECON_INVENTORY_20261217.csv"))
                .hasSameTextualContentAs(expected("2026-12-17/RECON_INVENTORY_20261217.csv"));
    }

    @Test
    void aLateFileClearsTheFindingsOfItsStore() throws Exception {
        scenario.runAll(DAY_2, INTAKE).runAll(DAY_2, IMPORTS).runAll(DAY_2, "salesReconciliationJob");
        assertThat(scenario.query(FINDINGS)).anyMatch(finding -> finding.startsWith("SALES 0004 "));

        // The missing tender file arrives: it says exactly what the store has sold.
        List<String> tenders = scenario.query("""
                SELECT json_build_object('registerId', register_id, 'tenderType', tender_type, 'amount', sum(gross_amount),
                                         'transactionCount', count(DISTINCT txn_id))::text
                FROM staging.sales_line WHERE business_date = '2026-12-17' AND store_id = '0004'
                GROUP BY register_id, tender_type""");
        Path file = scenario.inbox.storeFile(FileType.TENDER, "0004", DAY_2, "json");
        Files.writeString(file, "[" + String.join(",\n", tenders) + "]");
        announce("0004", file, tenders.size());
        for (String job : List.of("storeFileIntakeJob", "tenderImportJob", "salesReconciliationJob")) {
            assertThat(scenario.rerun(job, DAY_2, 1).getStatus().isUnsuccessful())
                    .isFalse();
        }

        assertThat(scenario.query(FINDINGS)).containsExactly("SALES 0002 R02/CASH CASH_SHORT");
    }

    @Test
    void withoutItsSalesAStoreIsNotAccusedOfShrinkage() throws Exception {
        Files.delete(scenario.inbox.storeFile(FileType.SALES, "0001", DAY_2, "csv"));
        scenario.runAll(DAY_2, INTAKE).runAll(DAY_2, IMPORTS).runAll(DAY_2, Scenario.RECONCILIATIONS);

        assertThat(scenario.query(FINDINGS))
                .filteredOn(finding -> finding.startsWith("INVENTORY"))
                .containsExactly(
                        "INVENTORY 0001 ALL STORE_NOT_RECONCILED",
                        "INVENTORY 0003 GRO-0001 SHRINKAGE",
                        "INVENTORY 0003 GRO-0002 SHRINKAGE",
                        "INVENTORY 0003 GRO-0003 SHRINKAGE",
                        "INVENTORY 0006 ALL STORE_NOT_RECONCILED");
        assertThat(scenario.query(FINDINGS))
                .filteredOn(finding -> finding.startsWith("SALES 0001"))
                .isNotEmpty()
                .allMatch(finding -> finding.endsWith(" MISSING_SALES"));
    }

    private void announce(String store, Path file, int records) throws Exception {
        Path manifestFile = scenario.inbox.storeFile(FileType.MANIFEST, store, DAY_2, "json");
        Manifest manifest = JsonDocuments.read(manifestFile, Manifest.class);
        List<Manifest.Entry> entries = new ArrayList<>(manifest.files());
        entries.replaceAll(entry -> entry.name().equals(file.getFileName().toString())
                ? new Manifest.Entry(entry.type(), entry.name(), Checksums.sha256(file), records)
                : entry);
        Files.writeString(
                manifestFile,
                JsonDocuments.write(
                        new Manifest(manifest.storeId(), manifest.businessDate(), manifest.generatedAt(), entries)));
    }
}
