package dev.nightshift.framework.observability;

import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.ExitStatus;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.listener.JobExecutionListener;
import org.springframework.batch.core.step.StepExecution;

/**
 * Closes a job with one summary line, and with an exit status that takes all steps into account.
 *
 * <p>Spring Batch copies the exit status of the last step. Rejected records in the first of three steps would not be
 * visible on the job.
 */
public final class JobOutcomeListener implements JobExecutionListener {

    private static final Logger log = LoggerFactory.getLogger(JobOutcomeListener.class);

    private final RejectTally rejects;
    private final MeterRegistry meters;

    public JobOutcomeListener(RejectTally rejects, MeterRegistry meters) {
        this.rejects = rejects;
        this.meters = meters;
    }

    @Override
    public void afterJob(JobExecution execution) {
        String job = execution.getJobInstance().getJobName();
        // Partitions are already included in the counts of their step.
        List<StepExecution> steps = execution.getStepExecutions().stream()
                .filter(step -> !step.getStepName().contains(StepNames.PARTITION_SEPARATOR))
                .toList();

        if (execution.getStatus() == BatchStatus.COMPLETED && !steps.isEmpty()) {
            execution.setExitStatus(combine(steps));
        }

        Map<String, Long> reasons = rejects.remove(execution.getId());
        steps.stream()
                .filter(step -> hasCode(step, ExitStatuses.COMPLETED_WITH_DISCREPANCIES) && step.getWriteCount() > 0)
                .forEach(step ->
                        meters.counter("nightshift.discrepancies", "job", job).increment(step.getWriteCount()));

        String line = job + " " + execution.getExitStatus().getExitCode() + " [exec=" + execution.getId() + " date="
                + execution.getJobParameters().getLocalDate(LogContext.BUSINESS_DATE) + "] "
                + Summary.duration(execution.getStartTime(), execution.getEndTime()) + " " + Summary.counts(steps)
                + (reasons.isEmpty() ? "" : " " + reasons);
        if (execution.getStatus() == BatchStatus.COMPLETED) {
            log.info(line);
        } else if (execution.getStatus() == BatchStatus.STOPPED) {
            log.warn("{} - start the job again with the same parameters to continue", line);
        } else {
            log.error(
                    "{} - {} - start the job again with the same parameters to continue from the last checkpoint",
                    line,
                    FailureReasons.of(execution));
        }
    }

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

    private static boolean hasCode(StepExecution step, ExitStatus status) {
        return status.getExitCode().equals(step.getExitStatus().getExitCode());
    }
}
