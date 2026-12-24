package dev.nightshift.app.domain;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * An accepted sales line.
 *
 * @param quantity negative for returns, like the amounts
 * @param grossAmount what the customer paid, including tax and after discount
 */
public record SalesLine(
        LocalDate businessDate,
        String storeId,
        String txnId,
        int lineNo,
        String registerId,
        String cashierId,
        LocalDateTime soldAt,
        TxnType txnType,
        String sku,
        int quantity,
        BigDecimal grossAmount,
        BigDecimal taxAmount,
        TaxCode taxCode,
        TenderType tenderType) {}
