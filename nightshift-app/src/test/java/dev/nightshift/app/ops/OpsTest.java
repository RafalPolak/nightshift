package dev.nightshift.app.ops;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.nightshift.app.NightshiftApplication;
import dev.nightshift.app.config.NightshiftProperties;
import dev.nightshift.framework.params.BusinessDate;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class OpsTest {

    private final JobRunner runner = mock();

    private NightlySchedule scheduleAt(String now) {
        NightshiftProperties properties = mock();
        when(properties.zone()).thenReturn(ZoneId.of("Europe/Berlin"));
        return new NightlySchedule(runner, Clock.fixed(Instant.parse(now), ZoneOffset.UTC), properties);
    }

    @ParameterizedTest
    @CsvSource({
        "2026-12-18T01:30:00Z, 2026-12-17",
        "2026-12-17T23:30:00Z, 2026-12-17", // already the 18th in Berlin
        "2026-12-17T22:30:00Z, 2026-12-16",
        "2027-01-01T02:00:00Z, 2026-12-31",
    })
    void theScheduleClosesTheDayBeforeAsSeenFromHeadquarters(String now, String expected) {
        scheduleAt(now).closeYesterday();

        verify(runner).launch("endOfDayCloseJob", BusinessDate.of(expected), false, "schedule");
    }

    @Test
    void theScheduleIsNotDisturbedByARefusal() {
        when(runner.launch(anyString(), any(), anyBoolean(), anyString()))
                .thenThrow(new JobRefusedException("already completed"));

        assertThatCode(() -> scheduleAt("2026-12-18T01:30:00Z").closeYesterday())
                .doesNotThrowAnyException();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "run",
                "run endOfDayCloseJob",
                "run endOfDayCloseJob 17.12.2026",
                "run endOfDayCloseJob 2026-12-17 extra",
                "restart",
                "restart abc",
                "restart 5 --rerun",
            })
    void theCommandLineExplainsItselfWithoutStartingAnything(String command) throws InterruptedException {
        assertThat(JobCommand.execute(NightshiftApplication.class, command.split(" ")))
                .isEqualTo(JobCommand.REFUSED);
    }

    @Test
    void theCommandLineHandlesOnlyItsOwnCommands() {
        assertThat(JobCommand.handles()).isFalse();
        assertThat(JobCommand.handles("--server.port=1")).isFalse();
        assertThat(JobCommand.handles("run")).isTrue();
        assertThat(JobCommand.handles("restart", "1")).isTrue();
    }

    @ParameterizedTest
    @CsvSource(
            nullValues = "null",
            value = {
                "null, null",
                "'', null",
                "a.B: one, a.B: one",
                "'a.B: one\n\tat x\nCaused by: c.D: two\n\tat y\nCaused by: e.F: three\n\tat z', e.F: three",
            })
    void theLastCauseOfAStackTraceIsTheProblem(String stackTrace, String expected) {
        assertThat(ExecutionQueries.rootCause(stackTrace)).isEqualTo(expected);
    }
}
