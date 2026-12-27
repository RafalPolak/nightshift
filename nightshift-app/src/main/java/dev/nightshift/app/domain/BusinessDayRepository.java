package dev.nightshift.app.domain;

import dev.nightshift.framework.params.BusinessDate;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Keeps the status of business days. Every change is logged, so the log shows how a day has progressed. */
@Repository
public class BusinessDayRepository {

    private static final Logger log = LoggerFactory.getLogger(BusinessDayRepository.class);

    private final JdbcClient jdbc;
    private final Clock clock;

    public BusinessDayRepository(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** The status of a day, or nothing when it has never been started. */
    public Optional<BusinessDayStatus> findStatus(BusinessDate date) {
        return jdbc.sql("SELECT status FROM ops.business_day WHERE business_date = :date")
                .param("date", date.value())
                .query(BusinessDayStatus.class)
                .optional();
    }

    /** Days before the given one that were started but not closed. */
    public List<BusinessDate> findUnclosedBefore(BusinessDate date) {
        return find("business_date < :date AND closed_at IS NULL", date);
    }

    /** Days after the given one that are closed. Their figures build on the days before. */
    public List<BusinessDate> findClosedAfter(BusinessDate date) {
        return find("business_date > :date AND closed_at IS NOT NULL", date);
    }

    private List<BusinessDate> find(String condition, BusinessDate date) {
        return jdbc
                .sql("SELECT business_date FROM ops.business_day WHERE " + condition + " ORDER BY business_date")
                .param("date", date.value())
                .query(LocalDate.class)
                .list()
                .stream()
                .map(BusinessDate::new)
                .toList();
    }

    /** Makes sure that a day exists, without touching the status of an existing one. */
    public void openIfAbsent(BusinessDate date) {
        jdbc.sql("""
                        INSERT INTO ops.business_day (business_date, status, opened_at) VALUES (:date, 'OPEN', :now)
                        ON CONFLICT (business_date) DO NOTHING""")
                .param("date", date.value())
                .param("now", OffsetDateTime.now(clock))
                .update();
    }

    /** Starts the processing of a day. For a rerun, this also opens a closed day again. */
    public void open(BusinessDate date) {
        jdbc.sql("""
                        INSERT INTO ops.business_day (business_date, status, opened_at) VALUES (:date, 'OPEN', :now)
                        ON CONFLICT (business_date) DO UPDATE
                        SET status = EXCLUDED.status, opened_at = EXCLUDED.opened_at, closed_at = NULL""")
                .param("date", date.value())
                .param("now", OffsetDateTime.now(clock))
                .update();
        log.info("Business day {} is open", date);
    }

    /**
     * Moves a day on to its next status.
     *
     * @throws IllegalStateException when the day is not in a status that allows this
     */
    public void moveTo(BusinessDate date, BusinessDayStatus next) {
        int updated = jdbc.sql("""
                        UPDATE ops.business_day
                        SET status = :next, closed_at = CASE WHEN :closed THEN coalesce(closed_at, :now) END
                        WHERE business_date = :date AND status IN (:predecessors)""")
                .param("next", next.name())
                .param("closed", next.isClosed())
                .param("now", OffsetDateTime.now(clock))
                .param("date", date.value())
                .param(
                        "predecessors",
                        next.predecessors().stream().map(Enum::name).toList())
                .update();
        if (updated == 0) {
            String current = findStatus(date).map(Enum::name).orElse("not opened");
            throw new IllegalStateException("Business day " + date + " cannot become " + next + ", it is " + current);
        }
        log.info("Business day {} is now {}", date, next);
    }
}
