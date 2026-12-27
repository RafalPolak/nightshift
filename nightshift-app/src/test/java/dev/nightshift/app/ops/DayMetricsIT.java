package dev.nightshift.app.ops;

import static dev.nightshift.app.Scenario.DAY_1;
import static dev.nightshift.app.Scenario.DAY_2;
import static org.assertj.core.api.Assertions.assertThat;

import dev.nightshift.app.IntegrationTest;
import dev.nightshift.app.Scenario;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/** The metrics of the latest day, and the endpoints that are exposed. */
@IntegrationTest
class DayMetricsIT {

    @Autowired
    private Scenario scenario;

    @Autowired
    private DayMetrics metrics;

    @Autowired
    private MockMvcTester mvc;

    @Test
    void showsTheLatestDayAndNothingOfTheOneBefore() throws Exception {
        scenario.reset().deliver(DAY_1).deliver(DAY_2);
        metrics.refresh();
        assertThat(published()).isEmpty();

        scenario.runAll(DAY_1, "endOfDayCloseJob");
        metrics.refresh();
        assertThat(published())
                .contains("nightshift_day_stores{delivery=\"VALIDATED\"} 6.0")
                .anyMatch(line -> line.startsWith("nightshift_day_timestamp_seconds{status=\"CLOSED\"} 1.7973792E9"))
                .noneMatch(line -> line.startsWith("nightshift_day_rejects"));

        scenario.runAll(DAY_2, "endOfDayCloseJob");
        metrics.refresh();
        assertThat(published())
                .contains(
                        "nightshift_day_stores{delivery=\"LATE\"} 1.0",
                        "nightshift_day_stores{delivery=\"QUARANTINED\"} 1.0",
                        "nightshift_day_stores{delivery=\"VALIDATED\"} 4.0",
                        "nightshift_day_discrepancies{type=\"MISSING_TENDER\"} 8.0",
                        "nightshift_day_discrepancies{type=\"SHRINKAGE\"} 3.0",
                        "nightshift_day_rejects{reason=\"INVALID_QUANTITY\"} 2.0",
                        "nightshift_day_revenue_eur{store=\"0002 Old Town\"} 16101.13")
                .noneMatch(line -> line.contains("status=\"CLOSED\""));
    }

    @Test
    void onlyHarmlessEndpointsAreExposed() {
        for (String endpoint : List.of("health", "info", "metrics", "prometheus")) {
            assertThat(mvc.get().uri("/actuator/" + endpoint)).as(endpoint).hasStatusOk();
        }
        for (String endpoint : List.of("env", "configprops", "beans", "heapdump", "loggers", "shutdown")) {
            assertThat(mvc.get().uri("/actuator/" + endpoint)).as(endpoint).hasStatus(404);
        }
    }

    private List<String> published() throws Exception {
        return mvc.get()
                .uri("/actuator/prometheus")
                .exchange()
                .getResponse()
                .getContentAsString()
                .lines()
                .filter(line -> line.startsWith("nightshift_day"))
                .toList();
    }
}
