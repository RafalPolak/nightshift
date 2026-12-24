package dev.nightshift.app.domain;

import java.math.BigDecimal;
import java.time.LocalDate;
import org.jspecify.annotations.Nullable;

/** Accepted takings of a register for one means of payment. */
public record Tender(
        LocalDate businessDate,
        String storeId,
        String registerId,
        TenderType tenderType,
        BigDecimal amount,
        int transactionCount,
        @Nullable String terminalBatchRef) {}
