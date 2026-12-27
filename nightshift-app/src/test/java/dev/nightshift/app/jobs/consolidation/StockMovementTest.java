package dev.nightshift.app.jobs.consolidation;

import static org.assertj.core.api.Assertions.assertThat;

import dev.nightshift.app.domain.StockPosition;
import dev.nightshift.framework.params.BusinessDate;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** The closing stock of an article, with and without a count. */
class StockMovementTest {

    @ParameterizedTest
    @CsvSource({
        // previous, sold, counted, received, adjusted, sales known, closing, variance
        "100, 10, 90,  0,  0, true,  90,   0",
        "100, 10, 85,  0,  0, true,  85,  -5",
        "100, 10, 137, 48, -1, true, 137,  0",
        "100, -2, 102, 0,  0, true,  102,  0",
        "100, 10,   ,  0,  0, false, 90,   0",
        "100,  0, 60,  0,  0, false, 60,   0",
    })
    void whatWasCountedCountsAndDifferencesNeedKnownSales(
            int previous,
            int sold,
            @Nullable Integer counted,
            int received,
            int adjusted,
            boolean comparable,
            int closing,
            int variance) {
        StockPosition position = new StockMovement(
                        "0001", "GRO-0001", previous, sold, counted, received, adjusted, comparable)
                .close(BusinessDate.of("2026-12-17"));

        assertThat(position.quantity()).isEqualTo(closing);
        assertThat(position.variance()).isEqualTo(variance);
    }
}
