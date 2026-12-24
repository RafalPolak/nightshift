package dev.nightshift.framework.task;

import dev.nightshift.framework.params.RunContext;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Function;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Brings back what an {@link ArchiveTask} has put away, for example to process a day again.
 *
 * <p>Files that are already there are newer than the archive and stay as they are. If there are several archives, the
 * latest one that contains a file wins. The archives themselves are kept.
 */
public final class RestoreTask implements Task {

    private final Function<RunContext, Path> archive;
    private final Function<RunContext, Path> target;

    /** @param archive full path of the first zip file, as given to the {@link ArchiveTask} */
    public RestoreTask(Function<RunContext, Path> archive, Function<RunContext, Path> target) {
        this.archive = archive;
        this.target = target;
    }

    @Override
    public long run(RunContext context) throws IOException {
        Path directory = target.apply(context).toAbsolutePath().normalize();
        long restored = 0;
        for (Path file : ArchiveTask.existingArchives(archive.apply(context)).reversed()) {
            restored += extractMissing(file, directory);
        }
        return restored;
    }

    private static long extractMissing(Path archive, Path directory) throws IOException {
        long restored = 0;
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            List<ZipEntry> entries = zip.stream().<ZipEntry>map(entry -> entry).toList();
            for (ZipEntry entry : entries) {
                Path file = directory.resolve(entry.getName()).normalize();
                if (!file.startsWith(directory)) {
                    throw new IOException(archive + " contains a file outside of its directory: " + entry.getName());
                }
                if (!Files.exists(file)) {
                    Files.createDirectories(file.getParent());
                    Files.copy(zip.getInputStream(entry), file);
                    restored++;
                }
            }
        }
        return restored;
    }
}
