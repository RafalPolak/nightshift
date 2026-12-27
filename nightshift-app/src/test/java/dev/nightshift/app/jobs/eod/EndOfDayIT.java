package dev.nightshift.app.jobs.eod;

import static dev.nightshift.app.Scenario.DAY_1;
import static dev.nightshift.app.Scenario.DAY_2;
import static dev.nightshift.app.Scenario.exitCode;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.InstanceOfAssertFactories.STRING;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import dev.nightshift.app.IntegrationTest;
import dev.nightshift.app.Scenario;
import dev.nightshift.app.files.FileType;
import dev.nightshift.app.files.JsonDocuments;
import dev.nightshift.app.files.Manifest;
import dev.nightshift.framework.io.Checksums;
import dev.nightshift.framework.params.BusinessDate;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.util.FileSystemUtils;

/** Runs whole business days, from the files in the inbox to the closed day. */
@IntegrationTest
class EndOfDayIT {

    private static final String JOB = "endOfDayCloseJob";
    private static final String DAYS = "SELECT business_date || ' ' || status FROM ops.business_day ORDER BY 1";

    @Autowired
    private Scenario scenario;

    private final ListAppender<ILoggingEvent> notifications = new ListAppender<>();
    private final Logger logger = (Logger) LoggerFactory.getLogger("dev.nightshift.app.jobs.eod");

    @BeforeEach
    void bothDaysAreDelivered() throws IOException {
        scenario.reset().deliver(DAY_1).deliver(DAY_2);
        notifications.start();
        logger.addAppender(notifications);
    }

    @AfterEach
    void stopListening() {
        logger.detachAppender(notifications);
    }

    @Test
    void closesBothSampleDaysWithTheDocumentedResults() throws Exception {
        assertThat(exitCode(scenario.run(JOB, DAY_1))).isEqualTo("COMPLETED");
        assertThat(exitCode(scenario.run(JOB, DAY_2))).isEqualTo("COMPLETED_WITH_DISCREPANCIES");

        assertThat(scenario.query(DAYS)).containsExactly("2026-12-16 CLOSED", "2026-12-17 CLOSED_WITH_EXCEPTIONS");
        List<String> files = scenario.filesIn(scenario.data.resolve("outbox"));
        assertThat(files).isEqualTo(scenario.filesIn(Scenario.expected("")));
        for (String file : files) {
            assertThat(scenario.outbox(file)).as(file).hasSameTextualContentAs(Scenario.expected(file));
        }
        assertThat(scenario.filesIn(scenario.data.resolve("inbox"))).isEmpty();
        assertThat(scenario.filesIn(scenario.data.resolve("archive")))
                .containsExactly("2026-12-16.zip", "2026-12-17.zip");
        assertThat(messages())
                .containsExactly(
                        "Business day 2026-12-16 is closed without exceptions",
                        "Business day 2026-12-17 is closed with exceptions: 2 incomplete deliveries,"
                                + " 12 rejected records, 13 discrepancies");
    }

    @Test
    void aRestartContinuesWithTheJobThatHasFailed() throws Exception {
        scenario.sql.update("DELETE FROM central.ledger_account WHERE posting = 'REVENUE_ZERO'");
        JobExecution failed;
        try {
            failed = scenario.run(JOB, DAY_1);
        } finally {
            scenario.sql.update(
                    "INSERT INTO central.ledger_account VALUES ('REVENUE_ZERO', '4020', 'Revenue zero rate')");
        }

        assertThat(failed.getStatus()).isEqualTo(BatchStatus.FAILED);
        assertThat(scenario.query(DAYS)).containsExactly("2026-12-16 POSTED");
        assertThat(scenario.filesIn(scenario.inbox.day(DAY_1)))
                .as("nothing is archived yet")
                .isNotEmpty();
        assertThat(messages())
                .singleElement(STRING)
                .startsWith("Business day 2026-12-16 could not be closed:"
                        + " financeExportJob: writeJournal: The journal does not balance: debit ");

        JobExecution restarted = scenario.run(JOB, DAY_1);

        assertThat(exitCode(restarted)).isEqualTo("COMPLETED");
        assertThat(restarted.getStepExecutions())
                .extracting(step -> step.getStepName().substring(JOB.length() + 1))
                .containsExactlyInAnyOrder(
                        "financeExportJob",
                        "markExported",
                        "publishRejects",
                        "publishSummary",
                        "archiveInbox",
                        "cleanUp",
                        "closeDay");
        assertThat(scenario.query(DAYS)).containsExactly("2026-12-16 CLOSED");
    }

    @Test
    void waitsForMoreFilesWhenTheDeliveryIsNotSufficient() throws Exception {
        for (String store : List.of("0001", "0002", "0003")) {
            FileSystemUtils.deleteRecursively(scenario.inbox.storeDirectory(store, DAY_1));
        }

        assertThat(scenario.run(JOB, DAY_1).getStatus()).isEqualTo(BatchStatus.FAILED);
        assertThat(scenario.query(DAYS)).containsExactly("2026-12-16 OPEN");
        scenario.deliver(DAY_1);

        assertThat(exitCode(scenario.run(JOB, DAY_1))).isEqualTo("COMPLETED");
        assertThat(scenario.query(DAYS)).containsExactly("2026-12-16 CLOSED");
    }

    /** The usual follow-up: the day is closed and archived, then the missing files arrive. */
    @Test
    void lateFilesAreAddedToTheArchivedOnesByARerun() throws Exception {
        scenario.runAll(DAY_1, JOB).runAll(DAY_2, JOB);
        assertThat(scenario.filesIn(scenario.data.resolve("inbox"))).isEmpty();

        List<String> tenders = scenario.query("""
                SELECT json_build_object('registerId', register_id, 'tenderType', tender_type, 'amount', sum(gross_amount),
                                         'transactionCount', count(DISTINCT txn_id))::text
                FROM staging.sales_line WHERE business_date = '2026-12-17' AND store_id = '0004'
                GROUP BY register_id, tender_type""");
        send("0004", FileType.TENDER, "json", "[" + String.join(",\n", tenders) + "]\n", tenders.size());
        List<String> counts = scenario.query("SELECT sku || ',' || quantity || ',0,0,NONE' FROM central.stock_position"
                + " WHERE business_date = '2026-12-17' AND store_id = '0006' ORDER BY sku");
        send(
                "0006",
                FileType.INVENTORY,
                "csv",
                "sku,countedQty,receivedQty,adjustmentQty,adjustmentReason\n" + String.join("\n", counts) + "\n",
                counts.size());

        assertThat(exitCode(scenario.rerun(JOB, DAY_2, 1))).isEqualTo("COMPLETED_WITH_DISCREPANCIES");

        assertThat(scenario.query(
                        "SELECT DISTINCT status FROM ops.store_day_status WHERE business_date = '2026-12-17'"))
                .containsExactly("VALIDATED");
        assertThat(scenario.query(
                        "SELECT store_id || ' ' || discrepancy_type FROM central.recon_discrepancy ORDER BY 1"))
                .containsExactly("0002 CASH_SHORT", "0003 SHRINKAGE", "0003 SHRINKAGE", "0003 SHRINKAGE");
        assertThat(scenario.filesIn(scenario.data.resolve("archive")))
                .containsExactly("2026-12-16.zip", "2026-12-17-2.zip", "2026-12-17.zip");
        assertThat(scenario.query(DAYS)).last().isEqualTo("2026-12-17 CLOSED_WITH_EXCEPTIONS");
    }

    @Test
    void pointsOutDaysOutOfOrder() throws Exception {
        scenario.runAll(DAY_2, JOB).runAll(DAY_1, JOB);
        assertThat(messages())
                .contains(
                        "Later business days are already closed: [2026-12-17]. Repeat them in this order after 2026-12-16.");

        notifications.list.clear();
        scenario.reset().deliver(DAY_1).deliver(DAY_2);
        FileSystemUtils.deleteRecursively(scenario.inbox.day(DAY_1));
        scenario.run(JOB, DAY_1);
        scenario.run(JOB, DAY_2);
        assertThat(messages())
                .contains(
                        "Earlier business days are not closed yet: [2026-12-16]. Stock of 2026-12-17 builds on them.");
    }

    @Test
    void cleansUpWhatIsNoLongerNeeded() throws Exception {
        scenario.runAll(DAY_1, JOB);
        scenario.sql.update("UPDATE batch.batch_job_execution SET create_time = create_time - interval '401 days'");
        scenario.sql.update("UPDATE staging.sales_line SET business_date = '2026-11-16' WHERE store_id = '0001'");
        scenario.sql.update("UPDATE staging.sales_line SET business_date = '2026-11-17' WHERE store_id = '0002'");

        scenario.runAll(DAY_2, JOB);

        assertThat(scenario.query("SELECT DISTINCT business_date::text FROM staging.sales_line ORDER BY 1"))
                .as("30 days before 2026-12-17 is 2026-11-17")
                .containsExactly("2026-11-17", "2026-12-16", "2026-12-17");
        assertThat(scenario.query("SELECT DISTINCT parameter_value FROM batch.batch_job_execution_params"))
                .containsExactly("2026-12-17");
        assertThat(
                        scenario.query(
                                "SELECT count(*) FROM batch.batch_step_execution_context c"
                                        + " LEFT JOIN batch.batch_step_execution s USING (step_execution_id) WHERE s.step_execution_id IS NULL"))
                .containsExactly("0");
        assertThat(scenario.query("SELECT job_name FROM batch.batch_job_instance WHERE job_name = '" + JOB + "'"))
                .hasSize(1);
    }

    private void send(String store, FileType type, String extension, String content, int records) throws IOException {
        BusinessDate day = DAY_2;
        Path file = scenario.inbox.storeFile(type, store, day, extension);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
        Path manifestFile = scenario.inbox.storeFile(FileType.MANIFEST, store, day, "json");
        Manifest manifest = JsonDocuments.read(
                Path.of(
                        "../sample-data/inbox/2026-12-17",
                        store,
                        manifestFile.getFileName().toString()),
                Manifest.class);
        List<Manifest.Entry> entries = new ArrayList<>(manifest.files());
        entries.replaceAll(entry ->
                entry.type() == type ? new Manifest.Entry(type, entry.name(), Checksums.sha256(file), records) : entry);
        Files.writeString(
                manifestFile,
                JsonDocuments.write(
                        new Manifest(manifest.storeId(), manifest.businessDate(), manifest.generatedAt(), entries)));
    }

    /** What somebody should know about the day, without the lines that only tell what is being done. */
    private List<String> messages() {
        return notifications.list.stream()
                .filter(event -> event.getLevel().isGreaterOrEqual(Level.WARN)
                        || event.getLoggerName().equals(LoggingDayNotifier.class.getName()))
                .map(ILoggingEvent::getFormattedMessage)
                .toList();
    }
}
