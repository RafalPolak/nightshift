package dev.nightshift.framework.observability;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.aopalliance.intercept.MethodInterceptor;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.ExitStatus;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.StepExecution;

/**
 * Gives a completed job an exit status that takes all of its steps into account.
 *
 * <p>Spring Batch copies the exit status of the last step. Rejected records in the first of three steps would not be
 * visible on the job.
 */
public final class JobOutcome {

    private JobOutcome() {}

    /**
     * Makes sure that the end of a job and its outcome are saved together.
     *
     * <p>Spring Batch saves that a job has ended, then calls the listeners, and then saves once more. If a listener set
     * the outcome, whoever asks in between would see a day without findings that in fact has some.
     */
    public static JobRepository savedWithTheEnd(JobRepository repository) {
        MethodInterceptor interceptor = call -> {
            if (call.getMethod().getName().equals("update")
                    && call.getArguments()[0] instanceof JobExecution execution
                    && execution.getEndTime() != null) {
                applyTo(execution);
            }
            return call.proceed();
        };
        ProxyFactory proxy = new ProxyFactory(JobRepository.class, interceptor);
        proxy.setTarget(repository);
        return (JobRepository) proxy.getProxy(JobRepository.class.getClassLoader());
    }

    /** Leaves jobs alone that have failed, were stopped or have no steps. */
    static void applyTo(JobExecution execution) {
        List<StepExecution> steps = stepsOf(execution);
        if (execution.getStatus() == BatchStatus.COMPLETED && !steps.isEmpty()) {
            execution.setExitStatus(combine(steps));
        }
    }

    /** The steps without their partitions, which are already included in the counts of their step. */
    static List<StepExecution> stepsOf(JobExecution execution) {
        return execution.getStepExecutions().stream()
                .filter(step -> !step.getStepName().contains(StepNames.PARTITION_SEPARATOR))
                .toList();
    }

    /** The outcome that needs the most attention wins. A job counts as {@code NOOP} only if no step has done anything. */
    private static ExitStatus combine(List<StepExecution> steps) {
        Set<String> codes =
                steps.stream().map(step -> step.getExitStatus().getExitCode()).collect(Collectors.toSet());
        if (codes.contains(ExitStatuses.COMPLETED_WITH_DISCREPANCIES.getExitCode())) {
            return ExitStatuses.COMPLETED_WITH_DISCREPANCIES;
        }
        if (codes.contains(ExitStatuses.COMPLETED_WITH_SKIPS.getExitCode())) {
            return ExitStatuses.COMPLETED_WITH_SKIPS;
        }
        return codes.equals(Set.of(ExitStatus.NOOP.getExitCode())) ? ExitStatus.NOOP : ExitStatus.COMPLETED;
    }
}
