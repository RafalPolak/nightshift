package dev.nightshift.app.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The order of the statuses. */
class BusinessDayStatusTest {

    @Test
    void onlyTheseStepsForwardAreAllowed() {
        List<String> allowed = new ArrayList<>();
        for (BusinessDayStatus from : BusinessDayStatus.values()) {
            for (BusinessDayStatus to : BusinessDayStatus.values()) {
                if (from != to && from.allows(to)) {
                    allowed.add(from + " > " + to);
                }
            }
            assertThat(from.allows(from)).isTrue();
        }

        assertThat(allowed)
                .containsExactly(
                        "OPEN > INTAKE_DONE",
                        "INTAKE_DONE > IMPORTED",
                        "IMPORTED > RECONCILED",
                        "RECONCILED > POSTED",
                        "POSTED > EXPORTED",
                        "EXPORTED > CLOSED",
                        "EXPORTED > CLOSED_WITH_EXCEPTIONS");
    }
}
