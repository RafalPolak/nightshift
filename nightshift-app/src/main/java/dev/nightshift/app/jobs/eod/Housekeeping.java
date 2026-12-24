package dev.nightshift.app.jobs.eod;

import dev.nightshift.app.config.NightshiftProperties;
import dev.nightshift.framework.params.RunContext;
import dev.nightshift.framework.task.Task;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Removes data that has served its purpose: imported records of older business days, and what Spring Batch remembers
 * about old executions. Results, rejects and the file registry are kept.
 */
@Component
class Housekeeping implements Task {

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

    @Override
    public long run(RunContext context) {
        return purgeStaging(context.businessDate().value().minusDays(settings.stagingRetentionDays()))
                + purgeMetadata(LocalDateTime.now(clock).minusDays(settings.metadataRetentionDays()));
    }

    private long purgeStaging(LocalDate oldestToKeep) {
        long rows = 0;
        for (String table : STAGING_TABLES) {
            rows += jdbc.sql("DELETE FROM " + table + " WHERE business_date < :oldest")
                    .param("oldest", oldestToKeep)
                    .update();
        }
        return rows;
    }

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
        return rows;
    }
}
