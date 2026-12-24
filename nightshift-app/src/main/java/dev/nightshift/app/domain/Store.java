package dev.nightshift.app.domain;

import java.time.LocalDate;

/** A shop as kept in the central database. */
public record Store(
        String storeId,
        String name,
        String region,
        String timezone,
        SalesFormat salesFormat,
        InventoryFormat inventoryFormat,
        boolean active,
        LocalDate openedOn) {}
