package dev.nightshift.app.ops;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.MultiGauge;
import io.micrometer.core.instrument.MultiGauge.Row;
import io.micrometer.core.instrument.Tags;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Publishes the result of the latest business day as metrics.
 *
 * <p>Counters alone would be of little use: a job runs for seconds once a night, and its counters are gone when the
 * process ends. These values are read from the database, so they also cover jobs run from the command line.
 */
@Component
class DayMetrics {

    private static final String LATEST = "(SELECT max(business_date) FROM ops.business_day)";

    private final JdbcClient jdbc;
    private final MultiGauge days;
    private final MultiGauge stores;
    private final MultiGauge discrepancies;
    private final MultiGauge rejects;
    private final MultiGauge revenue;

    DayMetrics(JdbcClient jdbc, MeterRegistry meters) {
        this.jdbc = jdbc;
        this.days = MultiGauge.builder("nightshift.day")
                .description("The latest business day as seconds since 1970, by its status")
                .baseUnit("timestamp.seconds")
                .register(meters);
        this.stores = MultiGauge.builder("nightshift.day.stores")
                .description("Stores of the latest business day by the state of their delivery")
                .register(meters);
        this.discrepancies = MultiGauge.builder("nightshift.day.discrepancies")
                .description("Discrepancies of the latest business day by type")
                .register(meters);
        this.rejects = MultiGauge.builder("nightshift.day.rejects")
                .description("Rejected records of the latest business day by reason")
                .register(meters);
        this.revenue = MultiGauge.builder("nightshift.day.revenue")
                .description("Revenue of the latest business day by store, including tax")
                .baseUnit("eur")
                .register(meters);
    }

    /**
     * Runs on a schedule and not when somebody asks for the metrics, so that monitoring cannot put load on the
     * database.
     */
    @Scheduled(fixedDelayString = "${nightshift.metrics.refresh}")
    void refresh() {
        publish(
                days,
                "status",
                "SELECT status AS name, extract(epoch FROM business_date) AS value FROM ops.business_day"
                        + " WHERE business_date = " + LATEST);
        publish(stores, "delivery", count("ops.store_day_status", "status"));
        publish(discrepancies, "type", count("central.recon_discrepancy", "discrepancy_type"));
        publish(rejects, "reason", count("ops.reject_record", "reason"));
        publish(
                revenue,
                "store",
                "SELECT store_id || ' ' || s.name AS name, gross_amount AS value FROM central.store_day_summary"
                        + " JOIN central.store s USING (store_id) WHERE business_date = " + LATEST);
    }

    private static String count(String table, String column) {
        return "SELECT " + column + " AS name, count(*) AS value FROM " + table + " WHERE business_date = " + LATEST
                + " GROUP BY " + column;
    }

    /** Replaces all values, so that nothing remains of the day before. */
    private void publish(MultiGauge gauge, String tag, String sql) {
        List<Row<?>> rows = jdbc
                .sql(sql)
                .query((row, index) -> Row.of(Tags.of(tag, row.getString("name")), row.getDouble("value")))
                .list()
                .stream()
                .<Row<?>>map(row -> row)
                .toList();
        gauge.register(rows, true);
    }
}
