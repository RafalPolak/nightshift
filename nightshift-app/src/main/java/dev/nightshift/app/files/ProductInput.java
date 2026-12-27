package dev.nightshift.app.files;

import dev.nightshift.app.domain.TaxCode;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import java.math.BigDecimal;

/** A line of the PRODUCTS file. Prices are in EUR with at most two decimals; the retail price includes tax. */
public record ProductInput(
        @NotBlank String sku,
        @NotBlank String name,
        @NotBlank String category,
        @NotBlank String supplierId,

        @NotNull @PositiveOrZero @Digits(integer = 10, fraction = 2) BigDecimal unitCost,

        @NotNull @Positive @Digits(integer = 10, fraction = 2) BigDecimal retailPrice,

        @NotNull TaxCode taxCode,
        @PositiveOrZero int reorderPoint,
        boolean active) {}
