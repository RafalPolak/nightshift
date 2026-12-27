package dev.nightshift.app.jobs.eod;

import dev.nightshift.framework.params.BusinessDate;

/** Tells people how a business day went. Replace the bean to send mails or chat messages instead of log entries. */
interface DayNotifier {

    /** Called once when the end-of-day job has completed, with or without exceptions. */
    void dayClosed(DaySummary summary);

    /**
     * Called when the end-of-day job has failed or was stopped.
     *
     * @param reason one line for the person who has to look at it
     */
    void dayFailed(BusinessDate date, String reason);
}
