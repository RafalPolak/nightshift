package dev.nightshift.framework.io;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** Writes small files so that readers see either the old or the complete new content. */
public final class AtomicFiles {

    private AtomicFiles() {}

    /** Writes a text as UTF-8 and creates missing directories. */
    public static void write(Path target, String text) {
        publish(target, part -> Files.writeString(part, text));
    }

    /** Copies a file and creates missing directories. */
    public static void copy(Path source, Path target) {
        publish(target, part -> Files.copy(source, part, StandardCopyOption.REPLACE_EXISTING));
    }

    private interface PartWriter {
        void write(Path part) throws IOException;
    }

    private static void publish(Path target, PartWriter writer) {
        Path part = target.resolveSibling(target.getFileName() + ".part");
        try {
            Files.createDirectories(target.toAbsolutePath().getParent());
            writer.write(part);
            Files.move(part, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot write " + target, e);
        }
    }
}
