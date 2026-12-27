package dev.nightshift.app.files;

import dev.nightshift.app.domain.TenderType;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import java.math.BigDecimal;
import org.jspecify.annotations.Nullable;

/**
 * An entry of the TENDER file.
 *
 * <p>Amounts have at most two decimals. The database would round others without a word, and takings would then differ from
 * what the store has reported.
 *
 * @param amount takings minus refunds, so it can be negative
 * @param terminalBatchRef reference of the card terminal's settlement; only for cards
 */
public record TenderInput(
        @NotBlank String registerId,
        @NotNull TenderType tenderType,
        @NotNull @Digits(integer = 10, fraction = 2) BigDecimal amount,
        @PositiveOrZero int transactionCount,
        @Nullable String terminalBatchRef) {}
