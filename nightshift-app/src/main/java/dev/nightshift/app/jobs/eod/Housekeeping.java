package dev.nightshift.app.jobs.eod;

import dev.nightshift.app.config.NightshiftProperties;
import dev.nightshift.framework.params.RunContext;
import dev.nightshift.framework.task.Task;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Removes data that has served its purpose: imported records of older business days, and what Spring Batch remembers
 * about old executions. Results, rejects and the file registry are kept.
 */
@Component
class Housekeeping implements Task {

    private static final Logger log = LoggerFactory.getLogger(Housekeeping.class);

    private static final List<String> STAGING_TABLES =
            List.of("staging.sales_line", "staging.inventory_count", "staging.tender");

    /** In an order that respects the foreign keys. */
    private static final List<String> METADATA_DELETIONS = List.of(
            "DELETE FROM batch.batch_step_execution_context WHERE step_execution_id IN (SELECT step_execution_id"
                    + " FROM batch.batch_step_execution JOIN batch.batch_job_execution USING (job_execution_id)"
                    + " WHERE job_instance_id IN (:instances))",
            "DELETE FROM batch.batch_step_execution WHERE job_execution_id IN (SELECT job_execution_id"
                    + " FROM batch.batch_job_execution WHERE job_instance_id IN (:instances))",
            "DELETE FROM batch.batch_job_execution_context WHERE job_execution_id IN (SELECT job_execution_id"
                    + " FROM batch.batch_job_execution WHERE job_instance_id IN (:instances))",
            "DELETE FROM batch.batch_job_execution_params WHERE job_execution_id IN (SELECT job_execution_id"
                    + " FROM batch.batch_job_execution WHERE job_instance_id IN (:instances))",
            "DELETE FROM batch.batch_job_execution WHERE job_instance_id IN (:instances)",
            "DELETE FROM batch.batch_job_instance WHERE job_instance_id IN (:instances)");

    private final JdbcClient jdbc;
    private final Clock clock;
    private final NightshiftProperties.Housekeeping settings;

    Housekeeping(JdbcClient jdbc, Clock clock, NightshiftProperties properties) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.settings = properties.housekeeping();
    }

    /**
     * Staging is counted from the business date and metadata from today. Repeating an old day therefore keeps the imported
     * records of the days around it.
     */
    @Override
    public long run(RunContext context) {
        return purgeStaging(context.businessDate().value().minusDays(settings.stagingRetentionDays()))
                + purgeMetadata(LocalDateTime.now(clock).minusDays(settings.metadataRetentionDays()));
    }

    /** The archive still has the files, so a purged day can be imported again. */
    private long purgeStaging(LocalDate oldestToKeep) {
        long rows = 0;
        for (String table : STAGING_TABLES) {
            rows += jdbc.sql("DELETE FROM " + table + " WHERE business_date < :oldest")
                    .param("oldest", oldestToKeep)
                    .update();
        }
        if (rows > 0) {
            log.info("Removed {} imported records of business days before {}", rows, oldestToKeep);
        }
        return rows;
    }

    /** Whole job instances only: a run whose history is incomplete could neither be continued nor recognised. */
    private long purgeMetadata(LocalDateTime cutoff) {
        List<Long> instances =
                jdbc.sql("""
                        SELECT job_instance_id FROM batch.batch_job_execution
                        GROUP BY job_instance_id HAVING max(create_time) < :cutoff""").param("cutoff", cutoff).query(Long.class).list();
        if (instances.isEmpty()) {
            return 0;
        }
        long rows = 0;
        for (String deletion : METADATA_DELETIONS) {
            rows += jdbc.sql(deletion).param("instances", instances).update();
        }
        log.info("Removed the history of {} runs that ended before {}", instances.size(), cutoff.toLocalDate());
        return rows;
    }
}
