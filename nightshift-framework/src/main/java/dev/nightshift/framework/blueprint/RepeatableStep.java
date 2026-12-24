package dev.nightshift.framework.blueprint;

import org.springframework.batch.core.job.JobInterruptedException;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.StepExecution;

/** Runs again when a failed job is restarted, even if it was completed before. */
record RepeatableStep(Step delegate) implements Step {

    @Override
    public String getName() {
        return delegate.getName();
    }

    @Override
    public boolean isAllowStartIfComplete() {
        return true;
    }

    @Override
    public void execute(StepExecution stepExecution) throws JobInterruptedException {
        delegate.execute(stepExecution);
    }
}
