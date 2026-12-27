package dev.nightshift.framework.blueprint;

import dev.nightshift.framework.observability.FailureReasons;
import dev.nightshift.framework.observability.LogContext;
import dev.nightshift.framework.observability.Summary;
import dev.nightshift.framework.params.RunContext;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;
import org.springframework.batch.core.ExitStatus;
import org.springframework.batch.core.job.JobInterruptedException;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.StepExecution;

/**
 * A step that is put together when it runs, once its business date and input are known.
 *
 * <p>Every execution gets its own reader, writer and counters, so partitions share no state. It replaces step-scoped
 * beans and keeps the types of reader, processor and writer checked by the compiler.
 */
final class LateBoundStep implements Step {

    /** Creates the actual step for one execution. */
    interface Binder {
        Step bind(StepExecution execution, RunContext context);
    }

    /** Creates a step that fails in the regular way, with the given cause. */
    interface FailingSteps {
        Step failing(String name, RuntimeException cause);
    }

    private static final Logger log = LoggerFactory.getLogger(LateBoundStep.class);

    private final String name;
    private final @Nullable String keyLabel;
    private final Binder binder;
    private final FailingSteps failures;
    private final JobRepository repository;

    /**
     * @param keyLabel name under which the partition is logged, or null when the step has no partitions of its own
     * @param failures creates the step that reports a problem found while binding
     */
    LateBoundStep(
            String name, @Nullable String keyLabel, Binder binder, FailingSteps failures, JobRepository repository) {
        this.name = name;
        this.keyLabel = keyLabel;
        this.binder = binder;
        this.failures = failures;
        this.repository = repository;
    }

    @Override
    public String getName() {
        return name;
    }

    /** Runs the actual step with its logging context, and closes it with one summary line. */
    @Override
    public void execute(StepExecution execution) throws JobInterruptedException {
        RunContext context = RunContext.of(execution);
        try (LogContext ignored = LogContext.forStep(execution, keyLabel, context.key())) {
            // Partitions are many and short, so the line at their end is enough.
            log.atLevel(keyLabel == null ? Level.INFO : Level.DEBUG).log("{} started", execution.getStepName());
            bind(execution, context).execute(execution);
            if (execution.getStatus().isUnsuccessful()) {
                recordReason(execution);
            }
            log.info(
                    "{} {} {} {}",
                    execution.getStepName(),
                    execution.getExitStatus().getExitCode(),
                    Summary.duration(execution.getStartTime(), execution.getEndTime()),
                    Summary.counts(List.of(execution)));
        }
    }

    /** Puts the reason in front of the stack trace, where {@link FailureReasons#recordedIn} finds it. */
    private void recordReason(StepExecution execution) {
        ExitStatus status = execution.getExitStatus();
        execution.setExitStatus(new ExitStatus(
                status.getExitCode(), FailureReasons.of(execution) + "\n" + status.getExitDescription()));
        try {
            repository.update(execution);
        } catch (RuntimeException e) {
            // The database may be the very reason. It is in the log in any case.
            log.warn("The reason for the failure could not be saved: {}", e.getMessage());
        }
    }

    /**
     * An exception thrown out of a step would leave its execution without an end in the job repository. Problems found
     * while binding are therefore reported by a step that fails with them.
     */
    private Step bind(StepExecution execution, RunContext context) {
        try {
            return binder.bind(execution, context);
        } catch (RuntimeException e) {
            return failures.failing(execution.getStepName(), e);
        }
    }
}
