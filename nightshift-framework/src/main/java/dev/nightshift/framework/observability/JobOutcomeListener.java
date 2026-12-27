package dev.nightshift.framework.observability;

import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.ExitStatus;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.listener.JobExecutionListener;
import org.springframework.batch.core.step.StepExecution;

/**
 * Opens a job with one line that says what is about to run, and closes it with a summary line and metrics. The outcome in
 * the summary comes from {@link JobOutcome}.
 */
public final class JobOutcomeListener implements JobExecutionListener {

    private static final Logger log = LoggerFactory.getLogger(JobOutcomeListener.class);

    private final RejectTally rejects;
    private final MeterRegistry meters;

    public JobOutcomeListener(RejectTally rejects, MeterRegistry meters) {
        this.rejects = rejects;
        this.meters = meters;
    }

    /** Names all parameters except the date, for example who has started the job and the number of a rerun. */
    @Override
    public void beforeJob(JobExecution execution) {
        String parameters = execution.getJobParameters().parameters().stream()
                .filter(parameter -> !parameter.name().equals(LogContext.BUSINESS_DATE))
                .map(parameter -> parameter.name() + "=" + parameter.value())
                .sorted()
                .collect(Collectors.joining(", "));
        log.info(
                "{} started {}{}",
                execution.getJobInstance().getJobName(),
                run(execution),
                parameters.isEmpty() ? "" : " {" + parameters + "}");
    }

    @Override
    public void afterJob(JobExecution execution) {
        String job = execution.getJobInstance().getJobName();
        List<StepExecution> steps = JobOutcome.stepsOf(execution);
        Map<String, Long> reasons = rejects.remove(execution.getId());
        steps.stream()
                .filter(step -> hasCode(step, ExitStatuses.COMPLETED_WITH_DISCREPANCIES) && step.getWriteCount() > 0)
                .forEach(step ->
                        meters.counter("nightshift.discrepancies", "job", job).increment(step.getWriteCount()));

        String line = job + " " + execution.getExitStatus().getExitCode() + " " + run(execution) + " "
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

    /** Identifies a run the same way in its first and its last line, so that both are found with one search. */
    private static String run(JobExecution execution) {
        return "[exec=" + execution.getId() + " date="
                + execution.getJobParameters().getLocalDate(LogContext.BUSINESS_DATE) + "]";
    }

    private static boolean hasCode(StepExecution step, ExitStatus status) {
        return status.getExitCode().equals(step.getExitStatus().getExitCode());
    }
}
