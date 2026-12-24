package dev.nightshift.framework.blueprint;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.nightshift.framework.params.BusinessDate;
import dev.nightshift.framework.params.RunContext;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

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
}
