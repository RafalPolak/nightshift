package dev.nightshift.app.ops;

import dev.nightshift.app.config.NightshiftProperties;
import dev.nightshift.framework.params.BusinessDate;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Starts the end-of-day job for the day before.
 *
 * <p>The schedule may fire several times a night. A day that has failed is continued, for example because more files have
 * arrived, and one that is complete is left alone.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
class NightlySchedule {

    static final String STARTED_BY = "schedule";

    private static final String JOB = "endOfDayCloseJob";
    private static final Logger log = LoggerFactory.getLogger(NightlySchedule.class);

    private final JobRunner runner;
    private final Clock clock;
    private final ZoneId zone;

    /** Logs the schedule, so that a wrong setting is noticed at startup and not the next morning. */
    NightlySchedule(
            JobRunner runner,
            Clock clock,
            NightshiftProperties properties,
            @Value("${nightshift.schedule.end-of-day-cron}") String cron) {
        this.runner = runner;
        this.clock = clock;
        this.zone = properties.zone();
        if (cron.equals(Scheduled.CRON_DISABLED)) {
            log.info("There is no schedule, jobs run only on request");
        } else {
            log.info("The end-of-day job is scheduled for '{}' in {}", cron, zone);
        }
    }

    /** A refusal is normal here: the day is already closed, or somebody has started a job by hand. */
    @Scheduled(cron = "${nightshift.schedule.end-of-day-cron}", zone = "${nightshift.zone}")
    void closeYesterday() {
        BusinessDate yesterday =
                new BusinessDate(LocalDate.now(clock.withZone(zone)).minusDays(1));
        try {
            runner.launch(JOB, yesterday, false, STARTED_BY);
        } catch (JobRefusedException e) {
            log.info("The end-of-day job was not started: {}", e.getMessage());
        }
    }
}
