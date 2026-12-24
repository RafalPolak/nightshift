package dev.nightshift.framework.blueprint;

import dev.nightshift.framework.observability.LogContext;
import dev.nightshift.framework.observability.Summary;
import dev.nightshift.framework.params.RunContext;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.batch.core.job.JobInterruptedException;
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

    private static final Logger log = LoggerFactory.getLogger(LateBoundStep.class);

    private final String name;
    private final @Nullable String keyLabel;
    private final Binder binder;
    private final FailingSteps failures;

    /** Creates a step that fails in the regular way, with the given cause. */
    interface FailingSteps {
        Step failing(String name, RuntimeException cause);
    }

    LateBoundStep(String name, @Nullable String keyLabel, Binder binder, FailingSteps failures) {
        this.name = name;
        this.keyLabel = keyLabel;
        this.binder = binder;
        this.failures = failures;
    }

    @Override
    public String getName() {
        return name;
    }

    @Override
    public void execute(StepExecution execution) throws JobInterruptedException {
        RunContext context = RunContext.of(execution);
        try (LogContext ignored = LogContext.forStep(execution, keyLabel, context.key())) {
            bind(execution, context).execute(execution);
            log.info(
                    "{} {} {} {}",
                    execution.getStepName(),
                    execution.getExitStatus().getExitCode(),
                    Summary.duration(execution.getStartTime(), execution.getEndTime()),
                    Summary.counts(List.of(execution)));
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
