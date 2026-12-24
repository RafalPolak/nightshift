package dev.nightshift.framework.observability;

import org.jspecify.annotations.Nullable;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.ExitStatus;
import org.springframework.batch.core.listener.StepExecutionListener;
import org.springframework.batch.core.step.StepExecution;

/** Gives a completed step an exit status that tells whether somebody should look at the result. */
public enum StepOutcomeListener implements StepExecutionListener {

    /** For steps where written records are normal. */
    RECORDS(false),

    /** For steps that write only what does not match. */
    DISCREPANCIES(true);

    private final boolean writesAreDiscrepancies;

    StepOutcomeListener(boolean writesAreDiscrepancies) {
        this.writesAreDiscrepancies = writesAreDiscrepancies;
    }

    @Override
    public @Nullable ExitStatus afterStep(StepExecution execution) {
        if (execution.getStatus() != BatchStatus.COMPLETED) {
            return null;
        }
        if (writesAreDiscrepancies && execution.getWriteCount() > 0) {
            return ExitStatuses.COMPLETED_WITH_DISCREPANCIES;
        }
        return execution.getSkipCount() > 0 ? ExitStatuses.COMPLETED_WITH_SKIPS : null;
    }
}
