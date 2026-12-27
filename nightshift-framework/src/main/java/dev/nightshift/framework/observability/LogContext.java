package dev.nightshift.framework.observability;

import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.slf4j.MDC;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.step.StepExecution;

/**
 * Adds run details to every log line written while the context is open, and restores the previous details afterwards.
 *
 * <p>A step sets the complete context itself instead of inheriting it, because partitions run on pooled threads.
 */
public final class LogContext implements AutoCloseable {

    public static final String JOB = "job";
    public static final String JOB_EXECUTION_ID = "jobExecutionId";
    public static final String BUSINESS_DATE = "businessDate";
    public static final String STEP = "step";

    private final @Nullable Map<String, String> previous;

    private LogContext(Map<String, String> values) {
        this.previous = MDC.getCopyOfContextMap();
        values.forEach(MDC::put);
    }

    /** For lines written between the steps of a job. */
    public static LogContext forJob(JobExecution execution) {
        return new LogContext(jobValues(execution));
    }

    /** @param keyLabel name under which the partition key is logged, for example {@code storeId} */
    public static LogContext forStep(StepExecution execution, @Nullable String keyLabel, @Nullable String key) {
        Map<String, String> values = jobValues(execution.getJobExecution());
        values.put(STEP, execution.getStepName());
        if (keyLabel != null && key != null) {
            values.put(keyLabel, key);
        }
        return new LogContext(values);
    }

    private static Map<String, String> jobValues(JobExecution execution) {
        Map<String, String> values = new LinkedHashMap<>();
        values.put(JOB, execution.getJobInstance().getJobName());
        values.put(JOB_EXECUTION_ID, String.valueOf(execution.getId()));
        values.put(BUSINESS_DATE, String.valueOf(execution.getJobParameters().getLocalDate(BUSINESS_DATE)));
        return values;
    }

    @Override
    public void close() {
        if (previous == null) {
            MDC.clear();
        } else {
            MDC.setContextMap(previous);
        }
    }
}
