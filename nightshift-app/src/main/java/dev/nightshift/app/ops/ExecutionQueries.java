package dev.nightshift.app.ops;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Reads what Spring Batch has recorded about job executions. */
@Repository
public class ExecutionQueries {

    /**
     * @param rerun number of the rerun, or null for the first run of a date
     * @param status technical state, for example {@code STARTED} or {@code COMPLETED}
     * @param result outcome of an ended run, for example {@code COMPLETED_WITH_SKIPS}
     * @param startedBy who has started it; jobs started by the end-of-day job carry the same name
     */
    public record Execution(
            long id,
            String job,
            LocalDate businessDate,
            @Nullable Long rerun,
            String status,
            String result,
            @Nullable String startedBy,
            @Nullable Instant startedAt,
            @Nullable Instant endedAt) {}

    /** @param problem root cause when the step has failed */
    public record Step(
            String name,
            String status,
            String result,
            @Nullable Instant startedAt,
            @Nullable Instant endedAt,
            long read,
            long written,
            long filtered,
            long skipped,
            @Nullable String problem) {}

    private static final String SELECT = """
            SELECT e.job_execution_id, i.job_name, d.parameter_value AS business_date, r.parameter_value AS rerun,
                   s.parameter_value AS started_by, e.status, e.exit_code, e.start_time, e.end_time
            FROM batch.batch_job_execution e
            JOIN batch.batch_job_instance i USING (job_instance_id)
            JOIN batch.batch_job_execution_params d
              ON d.job_execution_id = e.job_execution_id AND d.parameter_name = 'businessDate'
            LEFT JOIN batch.batch_job_execution_params r
              ON r.job_execution_id = e.job_execution_id AND r.parameter_name = 'rerun'
            LEFT JOIN batch.batch_job_execution_params s
              ON s.job_execution_id = e.job_execution_id AND s.parameter_name = 'startedBy'
            """;

    private final JdbcClient jdbc;

    ExecutionQueries(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** The latest executions, newest first. */
    public List<Execution> findLatest(@Nullable LocalDate businessDate, @Nullable String job, int limit) {
        return jdbc.sql(SELECT + """
                        WHERE (CAST(:date AS text) IS NULL OR d.parameter_value = :date)
                          AND (CAST(:job AS text) IS NULL OR i.job_name = :job)
                        ORDER BY e.job_execution_id DESC
                        LIMIT :limit""")
                .param("date", businessDate == null ? null : businessDate.toString())
                .param("job", job)
                .param("limit", limit)
                .query(ExecutionQueries::toExecution)
                .list();
    }

    public Execution get(long id) {
        return jdbc.sql(SELECT + "WHERE e.job_execution_id = :id")
                .param("id", id)
                .query(ExecutionQueries::toExecution)
                .optional()
                .orElseThrow(() -> new NotFoundException("There is no execution " + id));
    }

    /** The steps of an execution in the order in which they were started. */
    public List<Step> findSteps(long executionId) {
        return jdbc.sql("""
                        SELECT step_name, status, exit_code, exit_message, start_time, end_time, read_count, write_count,
                               filter_count, read_skip_count + write_skip_count + process_skip_count AS skip_count
                        FROM batch.batch_step_execution
                        WHERE job_execution_id = :id
                        ORDER BY step_execution_id""")
                .param("id", executionId)
                .query(ExecutionQueries::toStep)
                .list();
    }

    private static Execution toExecution(ResultSet row, int index) throws SQLException {
        String rerun = row.getString("rerun");
        return new Execution(
                row.getLong("job_execution_id"),
                row.getString("job_name"),
                LocalDate.parse(row.getString("business_date")),
                rerun == null ? null : Long.valueOf(rerun),
                row.getString("status"),
                row.getString("exit_code"),
                row.getString("started_by"),
                instant(row, "start_time"),
                instant(row, "end_time"));
    }

    private static Step toStep(ResultSet row, int index) throws SQLException {
        String status = row.getString("status");
        return new Step(
                row.getString("step_name"),
                status,
                row.getString("exit_code"),
                instant(row, "start_time"),
                instant(row, "end_time"),
                row.getLong("read_count"),
                row.getLong("write_count"),
                row.getLong("filter_count"),
                row.getLong("skip_count"),
                status.equals("FAILED") ? rootCause(row.getString("exit_message")) : null);
    }

    /** Spring Batch keeps the beginning of the stack trace. Its last cause says the most in a single line. */
    static @Nullable String rootCause(@Nullable String stackTrace) {
        if (stackTrace == null || stackTrace.isBlank()) {
            return null;
        }
        String marker = "Caused by: ";
        int cause = stackTrace.lastIndexOf(marker);
        String line =
                stackTrace.substring(cause < 0 ? 0 : cause + marker.length()).strip();
        return line.lines().findFirst().orElse(line);
    }

    /** Spring Batch records local times of the server without a time zone. */
    private static @Nullable Instant instant(ResultSet row, String column) throws SQLException {
        Timestamp time = row.getTimestamp(column);
        return time == null ? null : time.toInstant();
    }
}
