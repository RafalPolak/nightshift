package dev.nightshift.app.files;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.PositiveOrZero;

/** A line of the OPENING_STOCK file. */
public record OpeningStockInput(
        @NotBlank String storeId,
        @NotBlank String sku,
        @PositiveOrZero int quantity) {}
