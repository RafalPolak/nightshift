package dev.nightshift.app.jobs.consolidation;

import dev.nightshift.framework.params.BusinessDate;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.batch.core.BatchStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Looks up how earlier jobs of a business date ended, reruns included. */
@Repository
class JobHistory {

    /** @param executionId grows with every execution, so it tells which of two jobs has run later */
    record LastRun(String jobName, long executionId, BatchStatus status) {}

    private final JdbcClient jdbc;

    JobHistory(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** The latest execution of each of the given jobs, by job name. Jobs that have not run are left out. */
    Map<String, LastRun> lastRuns(BusinessDate date, List<String> jobNames) {
        return jdbc.sql("""
                        SELECT DISTINCT ON (i.job_name) i.job_name, e.job_execution_id AS execution_id, e.status
                        FROM batch.batch_job_execution e
                        JOIN batch.batch_job_instance i USING (job_instance_id)
                        JOIN batch.batch_job_execution_params p USING (job_execution_id)
                        WHERE i.job_name IN (:jobs) AND p.parameter_name = 'businessDate' AND p.parameter_value = :date
                        ORDER BY i.job_name, e.job_execution_id DESC""").param("jobs", jobNames).param("date", date.toString()).query(LastRun.class).list().stream()
                .collect(Collectors.toMap(LastRun::jobName, Function.identity()));
    }
}
