package dev.nightshift.app.jobs.consolidation;

import dev.nightshift.app.jobs.consolidation.JobHistory.LastRun;
import dev.nightshift.framework.params.RunContext;
import dev.nightshift.framework.task.Task;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.springframework.batch.core.BatchStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Lets a day be posted only when its data is complete and has been reconciled in its present form. */
@Component
class ConsolidationGuard implements Task {

    private static final List<String> IMPORTS = List.of("salesImportJob", "inventoryImportJob", "tenderImportJob");
    private static final List<String> RECONCILIATIONS = List.of("salesReconciliationJob", "inventoryReconciliationJob");
    private static final List<String> REQUIRED =
            Stream.concat(IMPORTS.stream(), RECONCILIATIONS.stream()).toList();

    private final JobHistory history;
    private final JdbcClient jdbc;

    ConsolidationGuard(JobHistory history, JdbcClient jdbc) {
        this.history = history;
        this.jdbc = jdbc;
    }

    /** @throws IllegalStateException when the day must not be posted */
    @Override
    public long run(RunContext context) {
        Map<String, LastRun> runs = history.lastRuns(context.businessDate(), REQUIRED);
        for (String job : REQUIRED) {
            LastRun run = runs.get(job);
            if (run == null || run.status() != BatchStatus.COMPLETED) {
                throw new IllegalStateException(job + " has not completed for " + context.businessDate() + " but is "
                        + (run == null ? "missing" : run.status()));
            }
        }
        // Executions are numbered in the order in which they start.
        for (String reconciliation : RECONCILIATIONS) {
            for (String dataImport : IMPORTS) {
                if (runs.get(reconciliation).executionId()
                        < runs.get(dataImport).executionId()) {
                    throw new IllegalStateException(dataImport + " has run again since " + reconciliation
                            + ", so the day has to be reconciled first");
                }
            }
        }
        requireStagingData(context);
        return 0;
    }

    /** Posting replaces a day's figures. Without staging data, which is kept for a while only, it would erase them. */
    private void requireStagingData(RunContext context) {
        boolean present = jdbc.sql("""
                        SELECT EXISTS (SELECT 1 FROM staging.sales_line WHERE business_date = :businessDate)
                            OR EXISTS (SELECT 1 FROM staging.inventory_count WHERE business_date = :businessDate)""")
                .params(context.sqlParameters())
                .query(Boolean.class)
                .single();
        if (!present) {
            throw new IllegalStateException("There is no imported data for " + context.businessDate()
                    + ". Import the day again before it is posted.");
        }
    }
}
