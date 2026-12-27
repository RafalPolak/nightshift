package dev.nightshift.framework.params;

import java.util.HashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.batch.core.step.StepExecution;

/**
 * What a step knows about its run.
 *
 * @param businessDate the day being processed
 * @param key the partition the step works on, such as one input file's key; null when the step is not partitioned
 */
public record RunContext(
        BusinessDate businessDate, @Nullable String key) {

    /** Where a partition's key is kept in its step execution context. */
    public static final String KEY_ATTRIBUTE = "nightshift.key";

    /** Takes the date from the job and the key from the partition, if there is one. */
    public static RunContext of(StepExecution execution) {
        return new RunContext(
                BusinessDate.from(execution.getJobExecution().getJobParameters()),
                execution.getExecutionContext().getString(KEY_ATTRIBUTE, null));
    }

    /** The same run for one input file. */
    public RunContext withKey(String newKey) {
        return new RunContext(businessDate, newKey);
    }

    /** @throws IllegalStateException when the step does not work on an input file */
    public String requireKey() {
        if (key == null) {
            throw new IllegalStateException("This run has no key; it is only available for file imports");
        }
        return key;
    }

    /** Values for the named SQL parameters {@code :businessDate} and {@code :key}. */
    public Map<String, @Nullable Object> sqlParameters() {
        Map<String, @Nullable Object> values = new HashMap<>();
        values.put("businessDate", businessDate.value());
        values.put("key", key);
        return values;
    }
}
