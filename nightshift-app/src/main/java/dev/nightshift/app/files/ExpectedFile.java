package dev.nightshift.app.files;

import dev.nightshift.app.domain.Store;
import dev.nightshift.framework.io.FileFormat;
import dev.nightshift.framework.params.BusinessDate;
import java.nio.file.Path;
import java.util.List;

/** A file a store has to deliver every business day, in the format agreed with that store. */
public record ExpectedFile(FileType type, Path path, FileFormat format, Class<? extends Record> recordType) {

    public static List<ExpectedFile> of(Store store, BusinessDate date, InboxLayout inbox) {
        String id = store.storeId();
        return List.of(
                new ExpectedFile(
                        FileType.SALES,
                        inbox.storeFile(
                                FileType.SALES, id, date, store.salesFormat().extension()),
                        store.salesFormat().fileFormat(),
                        SalesInput.class),
                new ExpectedFile(
                        FileType.INVENTORY,
                        inbox.storeFile(
                                FileType.INVENTORY,
                                id,
                                date,
                                store.inventoryFormat().extension()),
                        store.inventoryFormat().fileFormat(),
                        InventoryInput.class),
                new ExpectedFile(
                        FileType.TENDER,
                        inbox.storeFile(FileType.TENDER, id, date, "json"),
                        FileFormat.json(),
                        TenderInput.class));
    }

    public String name() {
        return path.getFileName().toString();
    }
}
