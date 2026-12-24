package dev.nightshift.app.files;

import dev.nightshift.app.domain.AdjustmentReason;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;

/**
 * A line of the INVENTORY file.
 *
 * @param adjustmentQty negative when pieces were taken out of stock
 */
public record InventoryInput(
        @NotBlank String sku,
        @PositiveOrZero int countedQty,
        @PositiveOrZero int receivedQty,
        int adjustmentQty,
        @NotNull AdjustmentReason adjustmentReason) {}
