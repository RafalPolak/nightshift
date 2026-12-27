package dev.nightshift.framework.observability;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.Locale;
import org.jspecify.annotations.Nullable;
import org.springframework.batch.core.step.StepExecution;

/** Formats counts and durations the same way in every summary line, whatever the locale of the server is. */
public final class Summary {

    private Summary() {}

    /** Adds up the counts of all given steps. */
    public static String counts(Collection<StepExecution> executions) {
        long read = executions.stream().mapToLong(StepExecution::getReadCount).sum();
        long written =
                executions.stream().mapToLong(StepExecution::getWriteCount).sum();
        long filtered =
                executions.stream().mapToLong(StepExecution::getFilterCount).sum();
        long skipped =
                executions.stream().mapToLong(StepExecution::getSkipCount).sum();
        return "read=" + read + " written=" + written + " filtered=" + filtered + " skipped=" + skipped;
    }

    /** In seconds with one decimal, or a dash when the start or the end is not known. */
    public static String duration(@Nullable LocalDateTime start, @Nullable LocalDateTime end) {
        if (start == null || end == null) {
            return "-";
        }
        return String.format(Locale.ROOT, "%.1fs", Duration.between(start, end).toMillis() / 1000.0);
    }
}
