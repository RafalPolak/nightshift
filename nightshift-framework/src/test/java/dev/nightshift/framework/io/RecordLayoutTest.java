package dev.nightshift.framework.io;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** The conversion between text, Java and SQL, which has to be strict. */
class RecordLayoutTest {

    enum Color {
        RED,
        BLUE
    }

    record Everything(
            String text,
            int count,
            @Nullable Integer maybeCount,
            long bigCount,
            boolean active,
            BigDecimal unitPrice,
            LocalDate day,
            LocalDateTime localTime,
            Instant createdAt,
            Color color) {}

    record Range(int low, int high) {
        Range {
            if (low == high) {
                throw new RejectedRecordException("EMPTY_RANGE", "low equals high");
            }
            if (low > high) {
                throw new IllegalArgumentException("low is above high");
            }
        }
    }

    record Unsupported(List<String> values) {}

    private static final Everything SAMPLE = new Everything(
            "a b",
            -5,
            null,
            9_000_000_000L,
            true,
            new BigDecimal("1234567.50"),
            LocalDate.of(2026, 12, 17),
            LocalDateTime.of(2026, 12, 17, 23, 5),
            Instant.parse("2026-12-17T22:05:00Z"),
            Color.BLUE);

    private final RecordLayout<Everything> layout = RecordLayout.of(Everything.class);

    private static Map<String, @Nullable String> sampleTexts() {
        Map<String, @Nullable String> values = new HashMap<>();
        values.put("text", "  a b ");
        values.put("count", "-5");
        values.put("maybeCount", " ");
        values.put("bigCount", "9000000000");
        values.put("active", "true");
        values.put("unitPrice", "1234567.50");
        values.put("day", "2026-12-17");
        values.put("localTime", "2026-12-17T23:05");
        values.put("createdAt", "2026-12-17T22:05:00Z");
        values.put("color", "BLUE");
        return values;
    }

    @Test
    void readsEverySupportedType() {
        assertThat(layout.read(sampleTexts())).isEqualTo(SAMPLE);
    }

    @Test
    void writesTextIndependentOfTheLocale() {
        assertThat(layout.texts(SAMPLE))
                .containsExactly(
                        "a b",
                        "-5",
                        "",
                        "9000000000",
                        "true",
                        "1234567.50",
                        "2026-12-17",
                        "2026-12-17T23:05",
                        "2026-12-17T22:05:00Z",
                        "BLUE");
    }

    @Test
    void bindsValuesByColumn() {
        assertThat(layout.sqlValues(SAMPLE))
                .containsEntry("unit_price", new BigDecimal("1234567.50"))
                .containsEntry("maybe_count", null)
                .containsEntry("color", "BLUE")
                .containsEntry("created_at", OffsetDateTime.of(2026, 12, 17, 22, 5, 0, 0, ZoneOffset.UTC));
    }

    @ParameterizedTest
    @CsvSource({
        "count, 0x1F, INVALID_COUNT",
        "count, 1.0, INVALID_COUNT",
        "count, , INVALID_COUNT",
        "count, +5, INVALID_COUNT",
        "count, \u0663, INVALID_COUNT", // three in Arabic digits, which Java would accept
        "bigCount, +5, INVALID_BIG_COUNT",
        "bigCount, 99999999999999999999, INVALID_BIG_COUNT",
        "active, yes, INVALID_ACTIVE",
        "active, TRUE, INVALID_ACTIVE",
        "unitPrice, '37,40', INVALID_UNIT_PRICE",
        "unitPrice, 1e5, INVALID_UNIT_PRICE",
        "unitPrice, 1 000, INVALID_UNIT_PRICE",
        "day, 17.12.2026, INVALID_DAY",
        "day, 2026-02-30, INVALID_DAY",
        "color, blue, INVALID_COLOR",
    })
    void rejectsAnythingThatIsNotExactlyAValue(String field, @Nullable String text, String reason) {
        Map<String, @Nullable String> values = sampleTexts();
        values.put(field, text);

        assertThatExceptionOfType(RejectedRecordException.class)
                .isThrownBy(() -> layout.read(values))
                .withMessageContaining(field)
                .extracting(RejectedRecordException::reason)
                .isEqualTo(reason);
    }

    @Test
    void acceptsFalseAsWell() {
        Map<String, @Nullable String> values = sampleTexts();
        values.put("active", "false");

        assertThat(layout.read(values).active()).isFalse();
    }

    @Test
    void rejectsRecordsTheirOwnConstructorRefuses() {
        RecordLayout<Range> ranges = RecordLayout.of(Range.class);

        assertThatExceptionOfType(RejectedRecordException.class)
                .isThrownBy(() -> ranges.read(Map.of("low", "2", "high", "1")))
                .withMessageContaining("low is above high")
                .extracting(RejectedRecordException::reason)
                .isEqualTo("INVALID_RECORD");
        assertThatExceptionOfType(RejectedRecordException.class)
                .isThrownBy(() -> ranges.read(Map.of("low", "2", "high", "2")))
                .extracting(RejectedRecordException::reason)
                .isEqualTo("EMPTY_RANGE");
    }

    @Test
    void refusesTypesItCannotConvertAndMissingWidths() {
        assertThatThrownBy(() -> RecordLayout.of(Unsupported.class)).hasMessageContaining("Unsupported.values");
        assertThatThrownBy(layout::widths).hasMessageContaining("@Width is missing on Everything.text");
    }
}
