package dev.nightshift.app.files;

import dev.nightshift.framework.params.BusinessDate;
import java.nio.file.Path;

/** Where results go, for example {@code {outbox}/2026-12-17/INTAKE_20261217.json}. */
public record OutboxLayout(Path outbox) {

    /** @param name kind of the result in capital letters, for example {@code INTAKE} */
    public Path file(String name, BusinessDate date, String extension) {
        return outbox.resolve(date.toString()).resolve(name + "_" + date.compact() + "." + extension);
    }
}
