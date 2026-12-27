package dev.nightshift.framework.task;

import dev.nightshift.framework.io.AtomicFiles;
import dev.nightshift.framework.params.RunContext;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.function.Function;
import java.util.zip.CRC32;
import java.util.zip.CheckedInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Brings back what an {@link ArchiveTask} has put away, for example to process a day again.
 *
 * <p>Files that are already there are newer than the archive and stay as they are. If there are several archives, the
 * latest one that contains a file wins. The archives themselves are kept.
 *
 * <p>Each file appears only when it is complete and intact. A file cut off by a crash would otherwise count as newer than
 * the archive, and the intact one would never come back.
 */
public final class RestoreTask implements Task {

    private static final Logger log = LoggerFactory.getLogger(RestoreTask.class);

    private final Function<RunContext, Path> archive;
    private final Function<RunContext, Path> target;

    /** @param archive full path of the first zip file, as given to the {@link ArchiveTask} */
    public RestoreTask(Function<RunContext, Path> archive, Function<RunContext, Path> target) {
        this.archive = archive;
        this.target = target;
    }

    /** Returns how many files were brought back. */
    @Override
    public long run(RunContext context) throws IOException {
        Path directory = target.apply(context).toAbsolutePath().normalize();
        long restored = 0;
        for (Path file : ArchiveTask.existingArchives(archive.apply(context)).reversed()) {
            long fromThis = extractMissing(file, directory);
            log.info("Restored {} files from {}", fromThis, file);
            restored += fromThis;
        }
        return restored;
    }

    /** @throws IOException when an entry points outside of the directory, as a manipulated archive could (Zip Slip) */
    private static long extractMissing(Path archive, Path directory) throws IOException {
        long restored = 0;
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            List<ZipEntry> entries = zip.stream().<ZipEntry>map(entry -> entry).toList();
            for (ZipEntry entry : entries) {
                Path file = directory.resolve(entry.getName()).normalize();
                if (!file.startsWith(directory)) {
                    throw new IOException(archive + " contains a file outside of its directory: " + entry.getName());
                }
                // Other tools add entries for directories, which are created together with their files.
                if (!entry.isDirectory() && !Files.exists(file)) {
                    AtomicFiles.publish(file, part -> extract(zip, entry, part));
                    restored++;
                }
            }
        }
        return restored;
    }

    /**
     * Unpacks one file and compares it with its checksum, which a {@link ZipFile} does not do by itself.
     *
     * @throws IOException when the archive is damaged. The message names the file, so that people know which one to replace
     */
    private static void extract(ZipFile zip, ZipEntry entry, Path target) throws IOException {
        CRC32 checksum = new CRC32();
        try (CheckedInputStream content = new CheckedInputStream(zip.getInputStream(entry), checksum)) {
            Files.copy(content, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (ZipException e) {
            // Not as a cause: the reason of a failed step is the innermost message, and this one names no file.
            throw new IOException(damaged(zip, entry) + ": " + e.getMessage());
        }
        if (checksum.getValue() != entry.getCrc()) {
            throw new IOException(damaged(zip, entry) + ": its checksum is wrong");
        }
    }

    private static String damaged(ZipFile zip, ZipEntry entry) {
        return zip.getName() + " is damaged and cannot give back " + entry.getName();
    }
}
