package dev.nightshift.app.jobs.eod;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.nightshift.app.domain.BusinessDayStatus;
import dev.nightshift.app.domain.StoreDayStatus;
import dev.nightshift.app.jobs.eod.DaySummary.StoreResult;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** When a day counts as exceptional, and the document for people. */
class DaySummaryTest {

    private static final LocalDate DAY = LocalDate.of(2026, 12, 17);

    private static StoreResult store(StoreDayStatus delivery, @Nullable String note, int rejects, int discrepancies) {
        return new StoreResult(
                "0001",
                "Shop | Bar",
                delivery,
                note,
                new BigDecimal("1234567.80"),
                new BigDecimal("100.05"),
                1200,
                new BigDecimal("12.34"),
                new BigDecimal("0.0150"),
                BigDecimal.ZERO,
                rejects,
                discrepancies);
    }

    @ParameterizedTest
    @CsvSource({
        "VALIDATED,   0, 0, 0, CLOSED",
        "LATE,        0, 0, 0, CLOSED_WITH_EXCEPTIONS",
        "QUARANTINED, 0, 0, 0, CLOSED_WITH_EXCEPTIONS",
        "VALIDATED,   1, 0, 0, CLOSED_WITH_EXCEPTIONS",
        "VALIDATED,   0, 1, 0, CLOSED_WITH_EXCEPTIONS",
        "VALIDATED,   0, 0, 1, CLOSED_WITH_EXCEPTIONS",
    })
    void anyFindingMakesADayExceptional(
            StoreDayStatus delivery,
            int rejects,
            int discrepancies,
            int masterDataRejects,
            BusinessDayStatus expected) {
        DaySummary summary =
                DaySummary.of(DAY, List.of(store(delivery, null, rejects, discrepancies)), masterDataRejects);

        assertThat(summary.result()).isEqualTo(expected);
        assertThat(DaySummaryDocument.render(summary).contains("## Needs attention"))
                .isEqualTo(expected != BusinessDayStatus.CLOSED);
    }

    @Test
    void theDocumentIsReadableAndKeepsItsStructure() {
        DaySummary summary = DaySummary.of(DAY, List.of(store(StoreDayStatus.LATE, "a|b\nis missing", 0, 0)), 3);

        assertThat(DaySummaryDocument.render(summary))
                .contains("| Revenue including tax | 1,234,567.80 EUR |")
                .contains("| 0001 Shop \\| Bar | 1,234,567.80 | 1200 | 12.34 | 1.50% | incomplete | 0 | 0 |")
                .contains("- 0001 Shop \\| Bar: a\\|b is missing\n")
                .endsWith("- Headquarters: 3 rejected records\n");
    }

    @Test
    void aStoreThatWasNeverCheckedIsAMistake() {
        DaySummary summary = DaySummary.of(DAY, List.of(store(StoreDayStatus.EXPECTED, null, 0, 0)), 0);

        assertThatThrownBy(() -> DaySummaryDocument.render(summary)).hasMessageContaining("has not been checked");
    }
}
