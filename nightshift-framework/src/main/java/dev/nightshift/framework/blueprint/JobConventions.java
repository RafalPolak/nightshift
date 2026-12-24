package dev.nightshift.framework.blueprint;

import dev.nightshift.framework.observability.JobOutcomeListener;
import dev.nightshift.framework.observability.LogContextJobListener;
import dev.nightshift.framework.observability.RejectTally;
import dev.nightshift.framework.params.BusinessDateParametersValidator;
import dev.nightshift.framework.params.RunContext;
import java.util.function.BiFunction;
import org.springframework.batch.core.ExitStatus;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.StepExecution;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.infrastructure.item.ItemStream;
import org.springframework.batch.infrastructure.repeat.RepeatStatus;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * What all jobs have in common: parameter checks, logging context, summary line, exit status and metrics.
 *
 * <p>Jobs that do not fit a blueprint start from here, so that they behave like all others.
 */
public final class JobConventions {

    /**
     * Matches every successful outcome of a step, with or without findings. Flows must use it instead of {@code next},
     * which continues only on exactly {@code COMPLETED} and fails the job on {@code COMPLETED_WITH_SKIPS}.
     */
    public static final String ANY_COMPLETED = "COMPLETED*";

    private final BatchPlatform platform;
    private final RejectTally rejects = new RejectTally();

    public JobConventions(BatchPlatform platform) {
        this.platform = platform;
    }

    /** Starts a job that follows the conventions. */
    public JobBuilder job(String name) {
        return new JobBuilder(StepBlueprint.requireValidName(name), platform.jobRepository())
                .validator(new BusinessDateParametersValidator())
                .observationRegistry(platform.observations())
                // Spring Batch calls afterJob in reverse order: the summary still has its logging context.
                .listener(new LogContextJobListener())
                .listener(new JobOutcomeListener(rejects, platform.meters()));
    }

    /** Creates a step that is put together when it runs. */
    public Step step(String jobName, String stepName, BiFunction<StepExecution, RunContext, Step> binder) {
        return new LateBoundStep(
                jobName + "." + StepBlueprint.requireValidName(stepName), null, binder::apply, this::failing);
    }

    /**
     * Runs an action in a transaction when a step starts from the beginning, but not when it continues after a failure.
     * To be registered as a stream of a chunk-oriented step, for example to remove what an earlier run has written.
     */
    public ItemStream onFirstStart(Runnable action) {
        TransactionTemplate transaction = new TransactionTemplate(platform.transactionManager());
        return new FirstStart(() -> "started", () -> transaction.executeWithoutResult(status -> action.run()));
    }

    /**
     * Makes a step run again whenever its job is restarted. Meant for steps that look at the outside world, such as a
     * directory, whose earlier result may be outdated.
     */
    public static Step repeatable(Step step) {
        return new RepeatableStep(step);
    }

    RejectTally rejects() {
        return rejects;
    }

    Step failing(String name, RuntimeException cause) {
        return new StepBuilder(name, platform.jobRepository())
                .tasklet(
                        (contribution, chunkContext) -> {
                            throw cause;
                        },
                        platform.transactionManager())
                .observationRegistry(platform.observations())
                .build();
    }

    Step noop(String name) {
        return new StepBuilder(name, platform.jobRepository())
                .tasklet(
                        (contribution, chunkContext) -> {
                            contribution.setExitStatus(ExitStatus.NOOP);
                            return RepeatStatus.FINISHED;
                        },
                        platform.transactionManager())
                .observationRegistry(platform.observations())
                .build();
    }
}
