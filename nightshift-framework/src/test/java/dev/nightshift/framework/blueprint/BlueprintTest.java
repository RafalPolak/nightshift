package dev.nightshift.framework.blueprint;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

import dev.nightshift.framework.params.BusinessDate;
import dev.nightshift.framework.params.RunContext;
import dev.nightshift.framework.params.RunParameters;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.JobInstance;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.StepExecution;

/** Blueprints, mappers and settings on their own, without a database. */
class BlueprintTest {

    private static final RunContext CONTEXT = new RunContext(BusinessDate.of("2026-12-17"), "a");

    @ParameterizedTest
    @ValueSource(strings = {"", "a.b", "a:b", "1a", "a b"})
    void namesMustNotContainSeparators(String name) {
        assertThatThrownBy(() -> new TaskStep(name, context -> 0)).hasMessageContaining("letters and digits only");
        assertThatThrownBy(() -> new JobBlueprint(name, "", new TaskStep("a", context -> 0)))
                .hasMessageContaining("letters and digits only");
    }

    @Test
    void jobsNeedStepsWithDifferentNames() {
        TaskStep step = new TaskStep("same", context -> 0);

        assertThatThrownBy(() -> new JobBlueprint("job", "", List.of())).hasMessageContaining("has no steps");
        assertThatThrownBy(() -> new JobBlueprint("job", "", step, step)).hasMessageContaining("two steps named same");
    }

    @Test
    void mapperStagesStopAtTheFirstRecordThatIsLeftOut() {
        RecordMapper<String, Integer> length = (text, context) -> text.isEmpty() ? null : text.length();
        RecordMapper<String, String> chain = length.then((number, context) -> context.key() + number);

        assertThat(chain.map("xyz", CONTEXT)).isEqualTo("a3");
        assertThat(chain.map("", CONTEXT)).isNull();
    }

    @Test
    void settingsRefuseValuesThatCannotWork() {
        Duration delay = Duration.ZERO;

        assertThat(BatchSettings.defaults().chunkSize()).isPositive();
        assertThatThrownBy(() -> new BatchSettings(0, 0, 0, delay, 1)).hasMessageContaining("chunkSize");
        assertThatThrownBy(() -> new BatchSettings(1, 0, 0, delay, 0)).hasMessageContaining("fetchSize");
        assertThatThrownBy(() -> new BatchSettings(1, -1, 0, delay, 1)).hasMessageContaining("skipLimit");
        assertThatThrownBy(() -> new BatchSettings(1, 0, -1, delay, 1)).hasMessageContaining("maxRetries");
        assertThatThrownBy(() -> new BatchSettings(1, 0, 0, Duration.ofMillis(-1), 1))
                .hasMessageContaining("retryDelay");
    }

    /** When the database is gone, neither the reason nor anything else can be saved. */
    @Test
    void aReasonThatCannotBeSavedDoesNoFurtherHarm() throws Exception {
        JobRepository repository = mock();
        doThrow(new IllegalStateException("no connection")).when(repository).update(any(StepExecution.class));
        Step lost = mock();
        doAnswer(call -> {
                    StepExecution execution = call.getArgument(0);
                    execution.setStatus(BatchStatus.UNKNOWN);
                    execution.addFailureException(new IOException("connection reset"));
                    return null;
                })
                .when(lost)
                .execute(any());
        JobExecution job =
                new JobExecution(1, new JobInstance(1, "job"), RunParameters.forDate(CONTEXT.businessDate()));
        StepExecution execution = new StepExecution(1, "job.step", job);

        new LateBoundStep("job.step", null, (step, run) -> lost, (name, cause) -> lost, repository).execute(execution);

        assertThat(execution.getStatus()).isEqualTo(BatchStatus.UNKNOWN);
        assertThat(execution.getExitStatus().getExitDescription()).startsWith("IOException: connection reset\n");
    }
}
