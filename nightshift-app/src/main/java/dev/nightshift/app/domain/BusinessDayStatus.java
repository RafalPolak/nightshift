package dev.nightshift.app.domain;

import java.util.Arrays;
import java.util.List;

/**
 * How far the processing of a business day has come.
 *
 * <p>There is no status for a failed run. The day keeps the status it has reached, and Spring Batch knows what failed.
 */
public enum BusinessDayStatus {
    OPEN,
    INTAKE_DONE,
    IMPORTED,
    RECONCILED,
    POSTED,
    EXPORTED,
    CLOSED,
    CLOSED_WITH_EXCEPTIONS;

    /** Whether the day is done, with or without exceptions. */
    public boolean isClosed() {
        return this == CLOSED || this == CLOSED_WITH_EXCEPTIONS;
    }

    /**
     * Tells whether a day may go from this status to the next. Staying in the same status is allowed, because a step may
     * be repeated after a crash. A closed day stays closed until it is opened again for a rerun.
     */
    public boolean allows(BusinessDayStatus next) {
        if (this == next) {
            return true;
        }
        return next.isClosed() ? this == EXPORTED : next.ordinal() == ordinal() + 1;
    }

    /** The statuses from which this one can be reached. */
    List<BusinessDayStatus> predecessors() {
        return Arrays.stream(values()).filter(status -> status.allows(this)).toList();
    }
}
