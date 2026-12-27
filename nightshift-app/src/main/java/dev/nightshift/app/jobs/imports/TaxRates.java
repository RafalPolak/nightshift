package dev.nightshift.app.jobs.imports;

import dev.nightshift.app.domain.TaxCode;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.EnumMap;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Calculates the tax contained in a price. The rates change only with a database migration. */
@Component
class TaxRates {

    private final Map<TaxCode, BigDecimal> rates = new EnumMap<>(TaxCode.class);

    /** Reads the rates once, at startup. */
    TaxRates(JdbcClient jdbc) {
        jdbc.sql("SELECT tax_code, rate FROM central.tax_code").query(resultSet -> {
            rates.put(TaxCode.valueOf(resultSet.getString("tax_code")), resultSet.getBigDecimal("rate"));
        });
    }

    /** Rounds half away from zero, so that a return cancels out its sale to the cent. */
    BigDecimal includedIn(BigDecimal grossAmount, TaxCode code) {
        BigDecimal rate = rates.get(code);
        return grossAmount.multiply(rate).divide(BigDecimal.ONE.add(rate), 2, RoundingMode.HALF_UP);
    }
}
