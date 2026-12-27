package dev.nightshift.framework.blueprint;

import dev.nightshift.framework.observability.FailureReasons;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.UnexpectedJobExecutionException;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.batch.core.step.StepExecution;
import org.springframework.batch.core.step.job.JobStep;

/** Runs another job with the same parameters, and passes on the reason when it fails. */
final class ChildJobStep extends JobStep {

    private final Job child;

    /** @param operator must run the job on the calling thread, see {@link JobConventions#childJob} */
    ChildJobStep(String name, Job child, JobOperator operator, BatchPlatform platform) {
        super(platform.jobRepository());
        this.child = child;
        setName(name);
        setJob(child);
        setJobOperator(operator);
        setJobParametersExtractor(
                (job, execution) -> execution.getJobExecution().getJobParameters());
        setObservationRegistry(platform.observations());
    }

    /** Spring Batch would say only that the job has failed. */
    @Override
    protected void doExecute(StepExecution execution) throws Exception {
        try {
            super.doExecute(execution);
        } catch (UnexpectedJobExecutionException e) {
            JobExecution failed = getJobRepository()
                    .getLastJobExecution(
                            child.getName(), execution.getJobExecution().getJobParameters());
            throw failed == null ? e : new IllegalStateException(FailureReasons.of(failed));
        }
    }
}
