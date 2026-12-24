package dev.nightshift.app.domain;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * An article as kept in the central database.
 *
 * @param listedOn business date of the last catalogue that contained it
 */
public record Product(
        String sku,
        String name,
        String category,
        String supplierId,
        BigDecimal unitCost,
        BigDecimal retailPrice,
        TaxCode taxCode,
        int reorderPoint,
        boolean active,
        LocalDate listedOn) {}
