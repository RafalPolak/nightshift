package dev.nightshift.app.jobs.intake;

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
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.util.FileSystemUtils;

/** Judges deliveries with every kind of defect a store could send. */
@IntegrationTest
class IntakeIT {

    private static final String JOB = "storeFileIntakeJob";
    private static final String STATUSES =
            "SELECT store_id || ' ' || status FROM ops.store_day_status WHERE business_date = ?::date ORDER BY 1";

    @Autowired
    private Scenario scenario;

    @BeforeEach
    void masterDataAndSampleDays() throws Exception {
        scenario.reset().deliver(DAY_1).deliver(DAY_2).runAll(DAY_1, "masterDataSyncJob");
    }

    @Test
    void approvesACompleteDelivery() throws Exception {
        JobExecution execution = scenario.run(JOB, DAY_1);

        assertThat(exitCode(execution)).isEqualTo("COMPLETED");
        assertThat(scenario.query(STATUSES, "2026-12-16")).hasSize(6).allMatch(row -> row.endsWith(" VALIDATED"));
        assertThat(scenario.query("SELECT DISTINCT status FROM ops.file_registry"))
                .containsExactly("VALID");
        assertThat(scenario.query("SELECT count(*) FROM ops.file_registry")).containsExactly("18");
        assertThat(scenario.filesIn(scenario.data.resolve("quarantine"))).isEmpty();
        assertThat(scenario.query("SELECT status FROM ops.business_day")).containsExactly("OPEN");
    }

    @Test
    void findsThePlantedDefectsAndStillGoesOn() throws Exception {
        scenario.runAll(DAY_1, JOB);

        JobExecution execution = scenario.run(JOB, DAY_2);

        assertThat(exitCode(execution)).isEqualTo("COMPLETED_WITH_SKIPS");
        assertThat(scenario.query(STATUSES, "2026-12-17"))
                .containsExactly(
                        "0001 VALIDATED",
                        "0002 VALIDATED",
                        "0003 VALIDATED",
                        "0004 LATE",
                        "0005 VALIDATED",
                        "0006 QUARANTINED");
        assertThat(scenario.filesIn(scenario.data.resolve("quarantine")))
                .containsExactly(
                        "2026-12-17/0006/INVENTORY_0006_20261217.csv",
                        "2026-12-17/0006/INVENTORY_0006_20261217.csv.reason");
        assertThat(scenario.inbox.storeFile(FileType.INVENTORY, "0006", DAY_2, "csv"))
                .exists();
        assertThat(scenario.data.resolve("outbox/2026-12-17/INTAKE_20261217.json"))
                .hasSameTextualContentAs(Scenario.expected("2026-12-17/INTAKE_20261217.json"));
    }

    @Test
    void failsWhenTooMuchIsMissingAndLooksAgainOnRestart() throws Exception {
        FileSystemUtils.deleteRecursively(scenario.inbox.storeDirectory("0001", DAY_1));
        FileSystemUtils.deleteRecursively(scenario.inbox.storeDirectory("0002", DAY_1));

        JobExecution failed = scenario.run(JOB, DAY_1);

        assertThat(failed.getStatus()).isEqualTo(BatchStatus.FAILED);
        assertThat(FailureReasons.of(failed))
                .isEqualTo(
                        "refuseDelivery: The delivery is not sufficient, 12 of 18 files are usable but 80 percent are"
                                + " required. Start the job again when more files have arrived.");
        assertThat(scenario.filesIn(scenario.data.resolve("outbox")))
                .as("the report is most useful when the delivery is not sufficient")
                .containsExactly("2026-12-16/INTAKE_20261216.json");
        scenario.deliver(DAY_1);
        JobExecution restarted = scenario.run(JOB, DAY_1);
        assertThat(exitCode(restarted)).isEqualTo("COMPLETED");
        assertThat(restarted.getJobInstance().getId())
                .isEqualTo(failed.getJobInstance().getId());
        assertThat(scenario.query(STATUSES, "2026-12-16")).hasSize(6).allMatch(row -> row.endsWith(" VALIDATED"));
    }

    @Test
    void failsWithoutAnyStore() throws Exception {
        scenario.sql.update("UPDATE central.store SET active = false");

        assertThat(scenario.run(JOB, DAY_1).getStatus()).isEqualTo(BatchStatus.FAILED);
        assertThat(Files.readString(scenario.data.resolve("outbox/2026-12-16/INTAKE_20261216.json")))
                .contains("\"unknownDirectories\" : [\n    \"0001\",");
    }

    @Test
    void checkingTheSameDeliveryTwiceGivesTheSameResult() throws Exception {
        scenario.runAll(DAY_1, JOB).runAll(DAY_2, JOB);
        Path report = scenario.data.resolve("outbox/2026-12-17/INTAKE_20261217.json");
        String first = Files.readString(report);

        scenario.rerun(JOB, DAY_2, 1);

        assertThat(report).hasContent(first);
        assertThat(scenario.query("SELECT count(*) FROM ops.file_registry WHERE business_date = '2026-12-17'"))
                .containsExactly("18");
    }

    private interface Tampering {
        void apply(IntakeIT test) throws Exception;
    }

    static Stream<Arguments> tamperings() {
        return Stream.of(
                delivery("LATE", "There is no manifest", test -> Files.delete(test.manifestFile())),
                delivery(
                        "QUARANTINED",
                        "The manifest cannot be used",
                        test -> Files.writeString(test.manifestFile(), "{")),
                delivery(
                        "QUARANTINED",
                        "businessDate is missing",
                        test -> Files.writeString(test.manifestFile(), "{\"storeId\":\"0001\",\"files\":[]}")),
                delivery("QUARANTINED", "belongs to store 0002", test -> test.changeManifest("\"0001\"", "\"0002\"")),
                delivery(
                        "QUARANTINED",
                        "belongs to store 0002 ERROR all is lost on",
                        test -> test.changeManifest("\"0001\"", "\"0002\\r\\nERROR\\tall is lost\"")),
                delivery("QUARANTINED", "on 2026-12-16", test -> test.changeManifest("2026-12-17\"", "2026-12-16\"")),
                delivery(
                        "QUARANTINED",
                        "Not a plain file name: ../0002/TENDER",
                        test -> test.changeManifest("TENDER_0001_20261217.json", "../0002/TENDER_0002_20261217.json")),
                delivery(
                        "QUARANTINED",
                        "is announced twice",
                        test -> test.changeManifest("TENDER_0001_20261217.json", "SALES_0001_20261217.csv")),
                delivery(
                        "QUARANTINED",
                        "Stores do not send a PRODUCTS file",
                        test -> test.changeManifest("\"TENDER\"", "\"PRODUCTS\"")),
                delivery(
                        "QUARANTINED",
                        "TENDER_0001_20261217.json is negative",
                        test -> test.changeManifest("\"recordCount\":9", "\"recordCount\":-9")),
                delivery(
                        "LATE",
                        "TENDER_0001_20261217.json was not announced",
                        test -> test.changeManifest("TENDER_0001_20261217.json", "OTHER.json")),
                delivery("LATE", "SALES_0001_20261217.csv is missing", test -> Files.delete(test.salesFile())),
                delivery("QUARANTINED", "The checksum differs", test -> Files.writeString(test.salesFile(), "x")),
                delivery(
                        "QUARANTINED",
                        "has 1 records but the manifest announces 713",
                        test -> test.replaceSales(
                                Files.readAllLines(test.salesFile()).subList(0, 2))),
                delivery(
                        "QUARANTINED",
                        "cannot be read: Unexpected header",
                        test -> test.replaceSales(List.of("a,b", "1,2"))),
                delivery(
                        "QUARANTINED",
                        "Same content as SALES_0001_20261216.csv",
                        test -> test.replaceSales(Files.readAllLines(
                                test.scenario.inbox.storeFile(FileType.SALES, "0001", DAY_1, "csv")))),
                delivery(
                        "QUARANTINED",
                        "TENDER_0001_20261217.json: The manifest announces this file as INVENTORY and not as TENDER",
                        test -> test.changeManifest("\"TENDER\"", "\"INVENTORY\"")),
                delivery("VALIDATED", "", IntakeIT::repeatInventoryOfTheDayBefore));
    }

    private static Arguments delivery(String status, String note, Tampering tampering) {
        return Arguments.of(status, note, tampering);
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("tamperings")
    void judgesADelivery(String status, String note, Tampering tampering) throws Exception {
        scenario.runAll(DAY_1, JOB);
        tampering.apply(this);

        scenario.run(JOB, DAY_2);

        assertThat(
                        scenario.query(
                                "SELECT status || ' ' || coalesce(note, '') FROM ops.store_day_status WHERE store_id = '0001' AND business_date = '2026-12-17'"))
                .singleElement()
                .asString()
                .startsWith(status + " ")
                .contains(note);
        assertThat(scenario.query(STATUSES, "2026-12-17"))
                .as("the other stores are not affected")
                .contains("0002 VALIDATED", "0003 VALIDATED", "0005 VALIDATED");
    }

    private Path manifestFile() {
        return scenario.inbox.storeFile(FileType.MANIFEST, "0001", DAY_2, "json");
    }

    private Path salesFile() {
        return scenario.inbox.storeFile(FileType.SALES, "0001", DAY_2, "csv");
    }

    private void changeManifest(String from, String to) throws IOException {
        String manifest = Files.readString(manifestFile());
        assertThat(manifest).contains(from);
        Files.writeString(manifestFile(), manifest.replace(from, to));
    }

    /** Replaces the content of the sales file and its checksum, but not the announced number of records. */
    private void replaceSales(List<String> lines) throws IOException {
        Files.writeString(salesFile(), String.join("\n", lines) + "\n");
        int records = lines.size() < 10 ? 713 : lines.size() - 1;
        announce(salesFile(), records);
    }

    private void repeatInventoryOfTheDayBefore() throws IOException {
        Path today = scenario.inbox.storeFile(FileType.INVENTORY, "0001", DAY_2, "csv");
        Files.writeString(today, Files.readString(scenario.inbox.storeFile(FileType.INVENTORY, "0001", DAY_1, "csv")));
        announce(today, 120);
    }

    private void announce(Path file, int records) throws IOException {
        Manifest manifest = JsonDocuments.read(manifestFile(), Manifest.class);
        List<Manifest.Entry> entries = new ArrayList<>(manifest.files());
        entries.replaceAll(entry -> entry.name().equals(file.getFileName().toString())
                ? new Manifest.Entry(entry.type(), entry.name(), Checksums.sha256(file), records)
                : entry);
        Files.writeString(
                manifestFile(),
                JsonDocuments.write(
                        new Manifest("0001", BusinessDate.of("2026-12-17").value(), manifest.generatedAt(), entries)));
    }
}
