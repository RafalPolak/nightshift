package dev.nightshift.app.files;

import dev.nightshift.framework.io.AtomicFiles;
import dev.nightshift.framework.params.BusinessDate;
import java.nio.file.Path;

/**
 * Keeps copies of files that could not be used, each with a {@code .reason} file.
 *
 * <p>The original stays in the inbox. If it were moved, checking the same delivery a second time would report the file as
 * missing instead of unusable.
 */
public record Quarantine(Path directory) {

    public void add(BusinessDate date, String storeId, Path file, String reason) {
        Path target = directory
                .resolve(date.toString())
                .resolve(storeId)
                .resolve(file.getFileName().toString());
        AtomicFiles.copy(file, target);
        AtomicFiles.write(target.resolveSibling(target.getFileName() + ".reason"), reason + "\n");
    }
}
