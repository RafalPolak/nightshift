package dev.nightshift.app.jobs.export;

import static dev.nightshift.app.Scenario.DAY_1;
import static dev.nightshift.app.Scenario.DAY_2;
import static dev.nightshift.app.Scenario.expected;
import static org.assertj.core.api.Assertions.assertThat;

import dev.nightshift.app.IntegrationTest;
import dev.nightshift.app.Scenario;
import dev.nightshift.framework.io.Checksums;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.beans.factory.annotation.Autowired;

/** The journal, and the cases in which it must not be published. */
@IntegrationTest
class FinanceExportIT {

    private static final String JOB = "financeExportJob";

    @Autowired
    private Scenario scenario;

    @BeforeEach
    void bothDaysArePosted() throws Exception {
        scenario.reset().deliver(DAY_1).deliver(DAY_2).post(DAY_1).post(DAY_2);
    }

    @Test
    void writesABalancedJournalInSpiteOfTheDifferences() throws Exception {
        scenario.runAll(DAY_1, JOB).runAll(DAY_2, JOB);

        Path journal = scenario.outbox("2026-12-17/GL_JOURNAL_20261217.dat");
        assertThat(journal).hasSameTextualContentAs(expected("2026-12-17/GL_JOURNAL_20261217.dat"));
        assertThat(Files.readString(scenario.outbox("2026-12-17/GL_JOURNAL_20261217.dat.sha256")))
                .isEqualTo(Checksums.sha256(journal) + "  GL_JOURNAL_20261217.dat\n");
        assertThat(Files.readAllLines(scenario.outbox("2026-12-16/GL_JOURNAL_20261216.dat"))
                        .getLast())
                .startsWith("T");
    }

    @Test
    void publishesNothingWhenPostingAndImportDisagree() throws Exception {
        scenario.sql.update("UPDATE central.daily_sales_fact SET gross_amount = gross_amount + 0.01"
                + " WHERE business_date = '2026-12-17' AND (store_id, sku) = (SELECT store_id, sku"
                + " FROM central.daily_sales_fact WHERE business_date = '2026-12-17' LIMIT 1)");

        assertRefused(scenario.run(JOB, DAY_2), "The journal does not balance");
        assertThat(scenario.outbox("2026-12-17/GL_JOURNAL_20261217.dat")).doesNotExist();
    }

    @Test
    void publishesNothingWhenAnAccountIsMissing() throws Exception {
        scenario.sql.update("DELETE FROM central.ledger_account WHERE posting = 'REVENUE_ZERO'");
        try {
            assertRefused(scenario.run(JOB, DAY_2), "The journal does not balance");
        } finally {
            scenario.sql.update(
                    "INSERT INTO central.ledger_account VALUES ('REVENUE_ZERO', '4020', 'Revenue zero rate')");
        }
    }

    @Test
    void publishesNothingForADayWithoutData() throws Exception {
        scenario.sql.execute("TRUNCATE staging.sales_line, staging.tender, central.daily_sales_fact");

        assertRefused(scenario.run(JOB, DAY_2), "There is nothing to export");
    }

    private static void assertRefused(JobExecution execution, String message) {
        assertThat(execution.getStatus()).isEqualTo(BatchStatus.FAILED);
        assertThat(execution.getAllFailureExceptions())
                .anySatisfy(e -> assertThat(e).hasMessageContaining(message));
    }
}
