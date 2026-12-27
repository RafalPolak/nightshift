package dev.nightshift.app.jobs.export;

import dev.nightshift.app.files.OutboxLayout;
import dev.nightshift.framework.blueprint.BlueprintJobFactory;
import dev.nightshift.framework.blueprint.ExportStep;
import dev.nightshift.framework.blueprint.JobBlueprint;
import dev.nightshift.framework.io.ControlTotals;
import dev.nightshift.framework.io.LineFormat;
import dev.nightshift.framework.io.Query;
import dev.nightshift.framework.params.RunContext;
import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import org.springframework.batch.core.job.Job;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Job 9: hands the day over to the general ledger. */
@Configuration(proxyBeanMethods = false)
class ExportJobs {

    /**
     * Takings are booked as reported, sales as posted. What is between them goes to its own account: to cash differences
     * when a register has reported its cash, and to unreconciled takings otherwise. The two halves come from different
     * tables, so the journal balances only if posting and import agree.
     */
    private static final String JOURNAL = """
            WITH takings AS (
                SELECT store_id, register_id, tender_type,
                       sum(sold) AS sold, sum(reported) AS reported, bool_or(is_report) AS is_reported
                FROM (SELECT store_id, register_id, tender_type, gross_amount AS sold, 0 AS reported, false AS is_report
                      FROM staging.sales_line WHERE business_date = :businessDate
                      UNION ALL
                      SELECT store_id, register_id, tender_type, 0, amount, true
                      FROM staging.tender WHERE business_date = :businessDate) t
                GROUP BY store_id, register_id, tender_type
            ), postings AS (
                SELECT store_id, 'TENDER_' || tender_type AS posting, reported AS amount FROM takings
                UNION ALL
                SELECT store_id, CASE WHEN tender_type = 'CASH' AND is_reported THEN 'CASH_DIFFERENCE' ELSE 'UNRECONCILED' END,
                       sold - reported
                FROM takings
                UNION ALL
                SELECT store_id, 'REVENUE_' || tax_code, tax_amount - gross_amount
                FROM central.daily_sales_fact WHERE business_date = :businessDate
                UNION ALL
                SELECT store_id, 'TAX_' || tax_code, -tax_amount
                FROM central.daily_sales_fact WHERE business_date = :businessDate AND tax_amount <> 0
            ), booked AS (
                SELECT p.store_id, a.account, a.description, sum(p.amount) AS amount
                FROM postings p
                JOIN central.ledger_account a USING (posting)
                GROUP BY p.store_id, a.account, a.description
                HAVING sum(p.amount) <> 0
            )
            SELECT row_number() OVER (ORDER BY store_id, account) AS line_no, store_id, account, description,
                   CAST(greatest(amount, 0) AS numeric(14, 2)) AS debit,
                   CAST(greatest(-amount, 0) AS numeric(14, 2)) AS credit
            FROM booked
            ORDER BY store_id, account""";

    @Bean
    Job financeExportJob(BlueprintJobFactory jobs, OutboxLayout outbox) {
        return jobs.create(new JobBlueprint(
                "financeExportJob",
                "Journal of the day for the general ledger",
                ExportStep.of(
                                "writeJournal",
                                Query.of(JOURNAL, JournalLine.class),
                                LineFormat.fixedWidth(JournalLine.class),
                                run -> outbox.file("GL_JOURNAL", run.businessDate(), "dat"))
                        .withHeader(ExportJobs::header)
                        .summing("debit", JournalLine::debit)
                        .summing("credit", JournalLine::credit)
                        .checkedBy(ExportJobs::requireBalance)
                        .withTrailer(ExportJobs::trailer)
                        .withChecksum()));
    }

    /** The document number is the same for every run of a day, so the ledger can recognise a replacement. */
    private static List<String> header(RunContext run) {
        String date = run.businessDate().compact();
        return List.of("H" + date + "EUR" + "NS-" + date);
    }

    /** Number of lines, sum of debit and sum of credit, so that the receiver can check that nothing is missing. */
    private static List<String> trailer(RunContext run, ControlTotals<JournalLine> totals) {
        return List.of(String.format(
                Locale.ROOT,
                "T%6d%15s%15s",
                totals.lineCount(),
                plain(totals.sum("debit")),
                plain(totals.sum("credit"))));
    }

    /**
     * @throws IllegalStateException when debit and credit differ, or there is nothing to export. The file is not
     *     published then
     */
    private static void requireBalance(ControlTotals<JournalLine> totals) {
        if (totals.lineCount() == 0) {
            throw new IllegalStateException("There is nothing to export. Has the day been posted?");
        }
        BigDecimal debit = totals.sum("debit");
        BigDecimal credit = totals.sum("credit");
        if (debit.compareTo(credit) != 0) {
            throw new IllegalStateException(
                    "The journal does not balance: debit " + plain(debit) + ", credit " + plain(credit));
        }
    }

    private static String plain(BigDecimal amount) {
        return amount.toPlainString();
    }
}
