package dev.nightshift.app.files;

import dev.nightshift.app.domain.InventoryFormat;
import dev.nightshift.app.domain.SalesFormat;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.time.LocalDate;

/** A line of the STORES file. */
public record StoreInput(
        @NotNull @Pattern(regexp = "\\d{4}") String storeId,
        @NotBlank String name,
        @NotBlank String region,
        @NotBlank String timezone,
        @NotNull SalesFormat salesFormat,
        @NotNull InventoryFormat inventoryFormat,
        boolean active,
        @NotNull LocalDate openedOn) {}
