package dev.nightshift.framework.observability;

import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.step.StepExecution;
import org.springframework.batch.infrastructure.item.ItemStreamException;
import org.springframework.core.NestedExceptionUtils;

/**
 * Says in one line why something has failed, for people who have to repair it.
 *
 * <p>Spring Batch records a stack trace that is cut off at some point, often before the cause. For partitions and for
 * jobs within jobs it records only that something has failed. Every failed step therefore keeps its reason in the first
 * line of its exit description.
 */
public final class FailureReasons {

    private static final int MAX_PARTITIONS = 3;

    private FailureReasons() {}

    /** The reasons of all failed steps, each with the name of its step. */
    public static String of(JobExecution execution) {
        String prefix = execution.getJobInstance().getJobName() + ".";
        String reasons = execution.getStepExecutions().stream()
                .filter(step -> step.getStatus().isUnsuccessful()
                        && !step.getStepName().contains(StepNames.PARTITION_SEPARATOR))
                .flatMap(step -> named(step.getStepName().replace(prefix, ""), step))
                .sorted()
                .collect(Collectors.joining("; "));
        return reasons.isEmpty() ? "see the log for the reason" : reasons;
    }

    /** The reason of a step that has just failed. If it has partitions, theirs are the ones that matter. */
    public static String of(StepExecution execution) {
        String prefix = execution.getStepName() + StepNames.PARTITION_SEPARATOR;
        List<String> partitions = execution.getJobExecution().getStepExecutions().stream()
                .filter(step ->
                        step.getStatus().isUnsuccessful() && step.getStepName().startsWith(prefix))
                .flatMap(step -> named(step.getStepName().substring(prefix.length()), step))
                .sorted()
                .toList();
        if (partitions.isEmpty()) {
            return execution.getFailureExceptions().stream()
                    .findFirst()
                    .map(FailureReasons::of)
                    .orElse("");
        }
        int more = partitions.size() - MAX_PARTITIONS;
        return partitions.stream().limit(MAX_PARTITIONS).collect(Collectors.joining("; "))
                + (more > 0 ? "; and " + more + " more" : "");
    }

    /** Reads the reason from an exit description, or returns null when there is none. */
    public static @Nullable String recordedIn(@Nullable String exitDescription) {
        return exitDescription == null
                ? null
                : exitDescription
                        .lines()
                        .findFirst()
                        .filter(line -> !line.isBlank())
                        .orElse(null);
    }

    /** Nothing for a step without a reason, for example one that only contains others. */
    private static Stream<String> named(String name, StepExecution step) {
        return Stream.ofNullable(recordedIn(step.getExitStatus().getExitDescription()))
                .map(reason -> name + ": " + reason);
    }

    /**
     * The first line of the innermost cause, which says the most. Its type is left out when the message was written to be
     * read by people.
     */
    public static String of(Throwable failure) {
        Throwable cause = NestedExceptionUtils.getMostSpecificCause(failure);
        String type = cause.getClass().getSimpleName();
        String message = recordedIn(cause.getMessage());
        if (message == null) {
            return type;
        }
        return cause instanceof IllegalStateException || cause instanceof ItemStreamException
                ? message
                : type + ": " + message;
    }
}
