package dev.nightshift.framework.blueprint;

import dev.nightshift.framework.observability.JobOutcome;
import dev.nightshift.framework.observability.JobOutcomeListener;
import dev.nightshift.framework.observability.LogContextJobListener;
import dev.nightshift.framework.observability.RejectTally;
import dev.nightshift.framework.params.BusinessDateParametersValidator;
import dev.nightshift.framework.params.RunContext;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.Comparator;
import java.util.Map;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.function.BiFunction;
import java.util.stream.Stream;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.ExitStatus;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.builder.FlowBuilder;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.job.flow.Flow;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.StepExecution;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.infrastructure.item.ItemStream;
import org.springframework.batch.infrastructure.repeat.RepeatStatus;
import org.springframework.core.task.TaskExecutor;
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
    private final Map<String, String> descriptions = new ConcurrentSkipListMap<>();

    public JobConventions(BatchPlatform platform) {
        this.platform = platform;
    }

    /**
     * Starts a job that follows the conventions.
     *
     * @param description what the job does, for the people who operate it
     */
    public JobBuilder job(String name, String description) {
        if (descriptions.putIfAbsent(name, description) != null) {
            throw new IllegalArgumentException("There is already a job named " + name);
        }
        return new JobBuilder(
                        StepBlueprint.requireValidName(name), JobOutcome.savedWithTheEnd(platform.jobRepository()))
                .validator(new BusinessDateParametersValidator())
                .observationRegistry(platform.observations())
                // Spring Batch calls afterJob in reverse order: the summary still has its logging context.
                .listener(new LogContextJobListener())
                .listener(new JobOutcomeListener(rejects, platform.meters()));
    }

    /** Descriptions of all jobs by name. */
    public Map<String, String> descriptions() {
        return Collections.unmodifiableMap(descriptions);
    }

    /** Creates a step that is put together when it runs. */
    public Step step(String jobName, String stepName, BiFunction<StepExecution, RunContext, Step> binder) {
        return new LateBoundStep(
                jobName + "." + StepBlueprint.requireValidName(stepName),
                null,
                binder::apply,
                this::failing,
                platform.jobRepository());
    }

    /**
     * Creates a step that runs another job with the parameters of this one. If it fails, a restart of this job restarts
     * the other one as well.
     *
     * <p>A child that has completed since this job was first started counts as done; somebody may have repaired it by
     * hand. One that had completed before is refused, because its results may be outdated.
     *
     * @param operator must run jobs on the calling thread, otherwise the step would end before the child does
     */
    public Step childJob(String jobName, Job child, JobOperator operator) {
        return step(jobName, child.getName(), (execution, run) -> {
            JobExecution parent = execution.getJobExecution();
            JobExecution last =
                    platform.jobRepository().getLastJobExecution(child.getName(), parent.getJobParameters());
            if (last != null && last.getStatus() == BatchStatus.COMPLETED) {
                if (last.getCreateTime().isBefore(firstStart(parent))) {
                    throw new IllegalStateException(child.getName() + " had already completed for " + run.businessDate()
                            + " before " + jobName + " was started. Start " + jobName
                            + " with a new 'rerun' number to run everything again.");
                }
                return ended(execution.getStepName(), last.getExitStatus());
            }
            return new ChildJobStep(execution.getStepName(), child, operator, platform);
        });
    }

    /** When the first attempt of this run was started. Restarts belong to the same run. */
    private LocalDateTime firstStart(JobExecution execution) {
        return platform.jobRepository().getJobExecutions(execution.getJobInstance()).stream()
                .map(JobExecution::getCreateTime)
                .min(Comparator.naturalOrder())
                .orElseGet(execution::getCreateTime);
    }

    /**
     * Creates a step that runs other steps at the same time and fails when one of them fails. The others are allowed to
     * finish; on a restart, only those that have failed run again.
     */
    public Step parallel(String jobName, String stepName, TaskExecutor executor, Step... steps) {
        Flow[] branches = Stream.of(steps).map(JobConventions::branch).toArray(Flow[]::new);
        String name = jobName + "." + StepBlueprint.requireValidName(stepName);
        return new StepBuilder(name, platform.jobRepository())
                .flow(new FlowBuilder<Flow>(name).split(executor).add(branches).build())
                .observationRegistry(platform.observations())
                .build();
    }

    /** By default a flow takes every outcome but exactly {@code COMPLETED} for a failure. */
    private static Flow branch(Step step) {
        return new FlowBuilder<Flow>(step.getName())
                .start(step)
                .on(ANY_COMPLETED)
                .end()
                .from(step)
                .on(ExitStatus.NOOP.getExitCode())
                .end()
                .from(step)
                .on("*")
                .fail()
                .build();
    }

    /**
     * Runs an action in a transaction when a step starts from the beginning, but not when it continues after a failure.
     * To be registered as a stream of a chunk-oriented step, for example to remove what an earlier run has written.
     *
     * @param input what the step reads, for the log
     */
    public ItemStream onFirstStart(String input, Runnable action) {
        TransactionTemplate transaction = new TransactionTemplate(platform.transactionManager());
        return new FirstStart(input, () -> "started", () -> transaction.executeWithoutResult(status -> action.run()));
    }

    /**
     * Makes a step run again whenever its job is restarted. Meant for steps that look at the outside world, such as a
     * directory, whose earlier result may be outdated.
     */
    public static Step repeatable(Step step) {
        return new RepeatableStep(step);
    }

    /** Shared by all jobs; the counts of each execution are kept apart. */
    RejectTally rejects() {
        return rejects;
    }

    /** A step that fails with the given cause, so that the failure is recorded like any other. */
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

    /** A step for the case that there is nothing to do. */
    Step noop(String name) {
        return ended(name, ExitStatus.NOOP);
    }

    /** A step that does nothing but end with the given status. */
    private Step ended(String name, ExitStatus exitStatus) {
        return new StepBuilder(name, platform.jobRepository())
                .tasklet(
                        (contribution, chunkContext) -> {
                            contribution.setExitStatus(exitStatus);
                            return RepeatStatus.FINISHED;
                        },
                        platform.transactionManager())
                .observationRegistry(platform.observations())
                .build();
    }
}
