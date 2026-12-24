package dev.nightshift.app.files;

import dev.nightshift.app.domain.TaxCode;
import dev.nightshift.app.domain.TenderType;
import dev.nightshift.app.domain.TxnType;
import dev.nightshift.framework.io.Width;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * A line of the SALES file.
 *
 * @param timestamp local time of the store
 * @param quantity always positive; the transaction type tells a sale from a return
 * @param unitPrice price of one piece including tax
 * @param discount taken off the whole line
 */
public record SalesInput(
        @Width(20) @NotBlank String txnId,
        @Width(4) @Positive int lineNo,
        @Width(3) @NotBlank String registerId,
        @Width(5) @NotBlank String cashierId,
        @Width(19) @NotNull LocalDateTime timestamp,
        @Width(6) @NotNull TxnType txnType,
        @Width(8) @NotBlank String sku,
        @Width(6) @Positive int quantity,
        @Width(10) @NotNull @PositiveOrZero BigDecimal unitPrice,
        @Width(10) @NotNull @PositiveOrZero BigDecimal discount,
        @Width(8) @NotNull TaxCode taxCode,
        @Width(7) @NotNull TenderType tenderType) {}
