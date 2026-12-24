package dev.nightshift.app.files;

import dev.nightshift.app.domain.TaxCode;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import java.math.BigDecimal;

/** A line of the PRODUCTS file. Prices are in EUR; the retail price includes tax. */
public record ProductInput(
        @NotBlank String sku,
        @NotBlank String name,
        @NotBlank String category,
        @NotBlank String supplierId,
        @NotNull @PositiveOrZero BigDecimal unitCost,
        @NotNull @Positive BigDecimal retailPrice,
        @NotNull TaxCode taxCode,
        @PositiveOrZero int reorderPoint,
        boolean active) {}
