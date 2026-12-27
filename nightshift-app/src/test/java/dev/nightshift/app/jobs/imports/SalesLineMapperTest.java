package dev.nightshift.app.jobs.imports;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.nightshift.app.domain.SalesLine;
import dev.nightshift.app.domain.TaxCode;
import dev.nightshift.app.domain.TenderType;
import dev.nightshift.app.domain.TxnType;
import dev.nightshift.app.files.SalesInput;
import dev.nightshift.framework.io.RejectedRecordException;
import dev.nightshift.framework.params.BusinessDate;
import dev.nightshift.framework.params.RunContext;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.simple.JdbcClient;

/** What was paid for a sales line, and the tax in it. */
class SalesLineMapperTest {

    private static final RunContext STORE = new RunContext(BusinessDate.of("2026-12-17"), "0001");

    private final SalesLineMapper mapper = new SalesLineMapper(mock(KnownProducts.class), rates());

    private static TaxRates rates() {
        JdbcClient jdbc = mock();
        JdbcClient.StatementSpec statement = mock();
        when(jdbc.sql(anyString())).thenReturn(statement);
        doAnswer(call -> {
                    RowCallbackHandler handler = call.getArgument(0);
                    for (String[] rate :
                            new String[][] {{"STANDARD", "0.2000"}, {"REDUCED", "0.1000"}, {"ZERO", "0.0000"}}) {
                        ResultSet row = mock();
                        when(row.getString("tax_code")).thenReturn(rate[0]);
                        when(row.getBigDecimal("rate")).thenReturn(new BigDecimal(rate[1]));
                        handler.processRow(row);
                    }
                    return null;
                })
                .when(statement)
                .query(any(RowCallbackHandler.class));
        return new TaxRates(jdbc);
    }

    private static SalesInput line(TxnType type, int quantity, String price, String discount, TaxCode taxCode) {
        return new SalesInput(
                "T1",
                1,
                "R01",
                "C1",
                LocalDateTime.of(2026, 12, 17, 9, 0),
                type,
                "GRO-0001",
                quantity,
                new BigDecimal(price),
                new BigDecimal(discount),
                taxCode,
                TenderType.CARD);
    }

    @ParameterizedTest
    @CsvSource({
        "SALE,   2, 6.00, 0.00, STANDARD,  2,  12.00,  2.00",
        "SALE,   1, 1.99, 0.00, REDUCED,   1,   1.99,  0.18",
        "SALE,   3, 1.15, 0.35, ZERO,      3,   3.10,  0.00",
        "SALE,   1, 0.03, 0.00, STANDARD,  1,   0.03,  0.01",
        "RETURN, 1, 0.03, 0.00, STANDARD, -1,  -0.03, -0.01",
        "RETURN, 2, 6.00, 1.20, STANDARD, -2, -10.80, -1.80",
    })
    void calculatesWhatWasPaidAndTheTaxInIt(
            TxnType type,
            int quantity,
            String price,
            String discount,
            TaxCode code,
            int signed,
            String gross,
            String tax) {
        SalesLine line = mapper.map(line(type, quantity, price, discount, code), STORE);

        assertThat(line).isNotNull();
        assertThat(line.quantity()).isEqualTo(signed);
        assertThat(line.grossAmount()).isEqualTo(new BigDecimal(gross));
        assertThat(line.taxAmount()).isEqualTo(new BigDecimal(tax));
        assertThat(line.storeId()).isEqualTo("0001");
    }

    @Test
    void leavesOutVoidedLines() {
        assertThat(mapper.map(line(TxnType.VOID, 1, "1.00", "0.00", TaxCode.ZERO), STORE))
                .isNull();
    }

    @Test
    void rejectsADiscountHigherThanThePrice() {
        assertThatExceptionOfType(RejectedRecordException.class)
                .isThrownBy(() -> mapper.map(line(TxnType.SALE, 1, "1.00", "1.01", TaxCode.ZERO), STORE))
                .extracting(RejectedRecordException::reason)
                .isEqualTo("INVALID_DISCOUNT");
    }
}
