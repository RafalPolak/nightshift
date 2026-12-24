package dev.nightshift.framework.observability;

import org.springframework.batch.core.ExitStatus;

/** Outcomes of a successful run that somebody should look at. Spring Batch treats both as completed. */
public final class ExitStatuses {

    /** All input was processed, but some records were rejected. */
    public static final ExitStatus COMPLETED_WITH_SKIPS = new ExitStatus("COMPLETED_WITH_SKIPS");

    /** A reconciliation found differences. */
    public static final ExitStatus COMPLETED_WITH_DISCREPANCIES = new ExitStatus("COMPLETED_WITH_DISCREPANCIES");

    private ExitStatuses() {}
}
