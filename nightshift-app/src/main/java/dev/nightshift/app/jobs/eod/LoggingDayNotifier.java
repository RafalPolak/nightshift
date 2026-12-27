package dev.nightshift.app.jobs.eod;

import dev.nightshift.app.domain.BusinessDayStatus;
import dev.nightshift.app.jobs.eod.DaySummary.Totals;
import dev.nightshift.framework.params.BusinessDate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Reports to the log, where monitoring can pick the line up: exceptions are warnings, failures are errors. */
@Component
class LoggingDayNotifier implements DayNotifier {

    private static final Logger log = LoggerFactory.getLogger(LoggingDayNotifier.class);

    @Override
    public void dayClosed(DaySummary summary) {
        if (summary.result() == BusinessDayStatus.CLOSED) {
            log.info("Business day {} is closed without exceptions", summary.businessDate());
            return;
        }
        Totals totals = summary.totals();
        log.warn(
                "Business day {} is closed with exceptions: {} incomplete deliveries, {} rejected records, {} discrepancies",
                summary.businessDate(),
                totals.incompleteDeliveries(),
                totals.rejects(),
                totals.discrepancies());
    }

    @Override
    public void dayFailed(BusinessDate date, String reason) {
        log.error("Business day {} could not be closed: {}", date, reason);
    }
}
