package dev.nightshift.framework.params;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.batch.core.job.parameters.InvalidJobParametersException;
import org.springframework.batch.core.job.parameters.JobParameters;
import org.springframework.batch.core.job.parameters.JobParametersBuilder;

/** The parameters that identify a run. */
class ParametersTest {

    private static final BusinessDate DAY = BusinessDate.of("2026-12-07");

    @Test
    void businessDateHasAnIsoAndACompactForm() {
        assertThat(DAY).hasToString("2026-12-07");
        assertThat(DAY.compact()).isEqualTo("20261207");
        assertThat(BusinessDate.from(RunParameters.forDate(DAY))).isEqualTo(DAY);
        assertThatThrownBy(() -> BusinessDate.from(new JobParameters()))
                .hasMessageContaining("'businessDate' is missing");
    }

    @Test
    void acceptsTheParametersThePlatformCreates() {
        BusinessDateParametersValidator validator = new BusinessDateParametersValidator();

        assertThatCode(() -> validator.validate(RunParameters.forDate(DAY))).doesNotThrowAnyException();
        assertThatCode(() -> validator.validate(new JobParametersBuilder(RunParameters.rerun(DAY, 1))
                        .addString("startedBy", "scheduler", false)
                        .toJobParameters()))
                .doesNotThrowAnyException();
    }

    static Stream<Arguments> refused() {
        LocalDate day = DAY.value();
        return Stream.of(
                Arguments.of("is required", new JobParametersBuilder()),
                Arguments.of(
                        "must be a java.time.LocalDate",
                        new JobParametersBuilder().addString("businessDate", "2026-12-07")),
                Arguments.of(
                        "must be identifying", new JobParametersBuilder().addLocalDate("businessDate", day, false)),
                Arguments.of("must be a java.lang.Long", dated().addString("rerun", "1")),
                Arguments.of("must be identifying", dated().addLong("rerun", 1L, false)),
                Arguments.of("must be 1 or higher", dated().addLong("rerun", 0L)),
                Arguments.of("'run.id' must not be identifying", dated().addLong("run.id", 1L)));
    }

    private static JobParametersBuilder dated() {
        return new JobParametersBuilder(RunParameters.forDate(DAY));
    }

    @ParameterizedTest
    @MethodSource("refused")
    void refusesParametersThatWouldBlurTheIdentityOfARun(String message, JobParametersBuilder parameters) {
        assertThatThrownBy(() -> new BusinessDateParametersValidator().validate(parameters.toJobParameters()))
                .isInstanceOf(InvalidJobParametersException.class)
                .hasMessageContaining(message);
    }

    @Test
    void contextOffersItsValuesToSql() {
        RunContext context = new RunContext(DAY, null);

        assertThat(context.sqlParameters())
                .containsEntry("businessDate", DAY.value())
                .containsEntry("key", null);
        assertThat(context.withKey("a").requireKey()).isEqualTo("a");
        assertThatThrownBy(context::requireKey).hasMessageContaining("no key");
    }
}
