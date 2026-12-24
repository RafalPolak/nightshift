package dev.nightshift.app.jobs.eod;

import dev.nightshift.framework.params.BusinessDate;

/** Tells people how a business day went. Replace the bean to send mails or chat messages instead of log entries. */
interface DayNotifier {

    void dayClosed(DaySummary summary);

    void dayFailed(BusinessDate date, String reason);
}
