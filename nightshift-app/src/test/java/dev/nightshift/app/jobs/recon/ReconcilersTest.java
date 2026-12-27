package dev.nightshift.app.jobs.recon;

import static org.assertj.core.api.Assertions.assertThat;

import dev.nightshift.app.domain.Discrepancy;
import dev.nightshift.app.domain.TenderType;
import dev.nightshift.app.jobs.recon.SalesReconciler.RegisterAmount;
import dev.nightshift.app.jobs.recon.StockReconciler.BookStock;
import dev.nightshift.app.jobs.recon.StockReconciler.Count;
import dev.nightshift.framework.params.BusinessDate;
import dev.nightshift.framework.params.RunContext;
import dev.nightshift.framework.recon.Tolerance;
import java.math.BigDecimal;
import java.util.List;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** The rules for differences in takings and stock, including their limits. */
class ReconcilersTest {

    private static final RunContext RUN = new RunContext(BusinessDate.of("2026-12-17"), null);

    @ParameterizedTest
    @CsvSource({
        "CASH,    100.00, 100.50,",
        "CASH,    100.00,  99.50,",
        "CASH,    100.00, 100.51, CASH_OVER",
        "CASH,    100.00,  99.49, CASH_SHORT",
        "CASH,   -100.00, -99.49, CASH_OVER",
        "CARD,    100.00, 100.00,",
        "CARD,    100.00, 100.01, CARD_MISMATCH",
        "VOUCHER, 100.00,  99.99, VOUCHER_MISMATCH",
        "CASH,    100.00,       , MISSING_TENDER",
        "CARD,          , 100.00, MISSING_SALES",
        "CARD,      0.00,       ,",
        "CARD,          ,   0.00,",
    })
    void comparesSalesWithTakings(
            TenderType type, @Nullable BigDecimal sales, @Nullable BigDecimal takings, @Nullable String expected) {
        SalesReconciler reconciler = new SalesReconciler(Tolerance.absolute(new BigDecimal("0.50")));
        SalesReconciler.Key key = new SalesReconciler.Key("0001", "R01", type);

        Discrepancy found = reconciler.reconcile(key, amount(type, sales), amount(type, takings), RUN);

        if (expected == null) {
            assertThat(found).isNull();
        } else {
            assertThat(found).isNotNull();
            assertThat(found.discrepancyType()).hasToString(expected);
            assertThat(found.itemKey()).isEqualTo("R01/" + type);
            assertThat(found.expected()).isEqualTo(sales);
            assertThat(found.actual()).isEqualTo(takings);
        }
    }

    private static @Nullable RegisterAmount amount(TenderType type, @Nullable BigDecimal amount) {
        return amount == null ? null : new RegisterAmount("0001", "R01", type, amount);
    }

    @Test
    void keysAreSortedAsTheDatabaseSortsThem() {
        assertThat(Stream.of(TenderType.values())
                        .map(type -> new SalesReconciler.Key("0001", "R01", type))
                        .sorted()
                        .map(key -> key.tenderType().name()))
                .isEqualTo(List.of("CARD", "CASH", "VOUCHER"));
    }

    @ParameterizedTest
    @CsvSource({
        // books, counted, received, adjusted, finding, value
        " 100, 100,  0,  0,           ,",
        " 100,  98,  0,  0,           ,",
        " 100, 102,  0,  0,           ,",
        " 100,  97,  0,  0, SHRINKAGE , -7.50",
        " 100, 103,  0,  0, SURPLUS   ,  7.50",
        " 100, 145, 48, -3,           ,",
        "    ,  48, 48,  0,           ,",
        "    ,   5,  0,  0, SURPLUS   , 12.50",
        " 100,    ,  0,  0, NOT_COUNTED,",
        "   0,    ,  0,  0,           ,",
    })
    void comparesBooksWithTheCount(
            @Nullable Integer books,
            @Nullable Integer counted,
            int received,
            int adjusted,
            @Nullable String expected,
            @Nullable BigDecimal value) {
        StockReconciler reconciler = new StockReconciler(Tolerance.percent(new BigDecimal("2")));
        BookStock book = books == null ? null : new BookStock("0001", "GRO-0001", books);
        Count count = counted == null
                ? null
                : new Count("0001", "GRO-0001", counted, received, adjusted, new BigDecimal("2.50"));

        Discrepancy found = reconciler.reconcile(new StockReconciler.Key("0001", "GRO-0001"), book, count, RUN);

        if (expected == null) {
            assertThat(found).isNull();
        } else {
            assertThat(found).isNotNull();
            assertThat(found.discrepancyType()).hasToString(expected);
            assertThat(found.valueAtCost()).isEqualTo(value);
        }
    }
}
