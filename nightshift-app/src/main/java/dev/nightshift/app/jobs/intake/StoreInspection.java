package dev.nightshift.app.jobs.intake;

import dev.nightshift.app.domain.FileStatus;
import dev.nightshift.app.domain.StoreDayStatus;
import dev.nightshift.app.files.FileType;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * What the intake found out about a store's delivery.
 *
 * @param note why the status is not {@code VALIDATED}
 * @param files the files that are there; missing ones are mentioned in the note
 */
record StoreInspection(
        String storeId, StoreDayStatus status, @Nullable String note, List<InspectedFile> files) {

    /** @param reason why the status is not {@code VALID} */
    record InspectedFile(
            FileType type,
            String name,
            String sha256,
            int recordCount,
            FileStatus status,
            @Nullable String reason) {}
}
