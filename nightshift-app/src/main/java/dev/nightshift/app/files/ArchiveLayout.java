package dev.nightshift.app.files;

import dev.nightshift.framework.params.BusinessDate;
import java.nio.file.Path;

/** Where processed inbox files are kept, one zip file per business day and run. */
public record ArchiveLayout(Path archive) {

    /** The first archive of a day. Further ones get a number, see {@code ArchiveTask}. */
    public Path file(BusinessDate date) {
        return archive.resolve(date + ".zip");
    }
}
