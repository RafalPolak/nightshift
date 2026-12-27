package dev.nightshift.app.domain;

import static dev.nightshift.app.domain.BusinessDayStatus.CLOSED;
import static dev.nightshift.app.domain.BusinessDayStatus.CLOSED_WITH_EXCEPTIONS;
import static dev.nightshift.app.domain.BusinessDayStatus.EXPORTED;
import static dev.nightshift.app.domain.BusinessDayStatus.IMPORTED;
import static dev.nightshift.app.domain.BusinessDayStatus.INTAKE_DONE;
import static dev.nightshift.app.domain.BusinessDayStatus.OPEN;
import static dev.nightshift.app.domain.BusinessDayStatus.POSTED;
import static dev.nightshift.app.domain.BusinessDayStatus.RECONCILED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.nightshift.app.IntegrationTest;
import dev.nightshift.app.Scenario;
import dev.nightshift.framework.params.BusinessDate;
import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

/** The status of a day in the database. */
@IntegrationTest
@Transactional
class BusinessDayIT {

    private static final BusinessDate DAY = BusinessDate.of("2026-12-17");

    @Autowired
    private BusinessDayRepository days;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private Scenario scenario;

    @BeforeEach
    void emptyDatabase() throws IOException {
        scenario.reset();
    }

    @Test
    void openingAnExistingDayIfAbsentLeavesItsStatusAlone() {
        days.openIfAbsent(DAY);
        days.moveTo(DAY, INTAKE_DONE);
        days.openIfAbsent(DAY);

        assertThat(days.findStatus(DAY)).contains(INTAKE_DONE);
    }

    @Test
    void aDayPassesThroughAllStatusesAndCanBeOpenedAgain() {
        assertThat(days.findStatus(DAY)).isEmpty();
        days.open(DAY);
        assertThat(days.findStatus(DAY)).contains(OPEN);

        for (BusinessDayStatus next : List.of(INTAKE_DONE, IMPORTED, RECONCILED, POSTED, EXPORTED)) {
            days.moveTo(DAY, next);
            assertThat(days.findStatus(DAY)).contains(next);
            assertThat(isClosedInDatabase()).isFalse();
        }
        days.moveTo(DAY, CLOSED);
        days.moveTo(DAY, CLOSED);
        assertThat(isClosedInDatabase()).isTrue();

        days.open(DAY);
        assertThat(days.findStatus(DAY)).contains(OPEN);
        assertThat(isClosedInDatabase()).isFalse();
    }

    @Test
    void refusesToSkipAStatus() {
        assertThatThrownBy(() -> days.moveTo(DAY, INTAKE_DONE)).hasMessageContaining("it is not opened");
        days.open(DAY);

        assertThatThrownBy(() -> days.moveTo(DAY, CLOSED_WITH_EXCEPTIONS))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Business day 2026-12-17 cannot become CLOSED_WITH_EXCEPTIONS, it is OPEN");
        assertThat(days.findStatus(DAY)).contains(OPEN);
    }

    private boolean isClosedInDatabase() {
        return jdbc.sql("SELECT closed_at IS NOT NULL FROM ops.business_day")
                .query(Boolean.class)
                .single();
    }
}
