package dev.nightshift.app.files;

import static org.assertj.core.api.Assertions.assertThat;

import dev.nightshift.app.domain.TenderType;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import java.math.BigDecimal;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** The limits of reported amounts. */
class TenderInputTest {

    private final Validator validator =
            Validation.buildDefaultValidatorFactory().getValidator();

    /** The column has two decimals. PostgreSQL would round 12.345 without a word. */
    @ParameterizedTest
    @CsvSource({
        "12.34, true",
        "12.3, true",
        "12, true",
        "-37.40, true",
        "9999999999.99, true",
        "12.345, false",
        "10000000000, false",
    })
    void takingsAreAcceptedOnlyIfTheyCanBeStoredUnchanged(BigDecimal amount, boolean accepted) {
        TenderInput input = new TenderInput("R01", TenderType.CASH, amount, 1, null);

        assertThat(validator.validate(input).isEmpty()).isEqualTo(accepted);
    }
}
