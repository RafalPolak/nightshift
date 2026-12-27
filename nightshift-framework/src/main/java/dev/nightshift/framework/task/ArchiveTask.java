package dev.nightshift.framework.task;

import dev.nightshift.framework.params.RunContext;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Moves the files of a directory into a zip file.
 *
 * <p>Files are deleted only after the finished archive has its final name, and an existing archive is never
 * overwritten. If a run is interrupted while deleting, the next one puts the remaining files into another archive.
 */
public final class ArchiveTask implements Task {

    private static final Logger log = LoggerFactory.getLogger(ArchiveTask.class);
    private static final int BUFFER_SIZE = 1 << 16;

    private final Function<RunContext, Path> source;
    private final Function<RunContext, Path> archive;

    /** @param archive full path of the zip file, including the {@code .zip} extension */
    public ArchiveTask(Function<RunContext, Path> source, Function<RunContext, Path> archive) {
        this.source = source;
        this.archive = archive;
    }

    /** Returns how many files were moved. A directory that is missing or empty leads to no archive at all. */
    @Override
    public long run(RunContext context) throws IOException {
        Path directory = source.apply(context);
        List<Path> files = filesIn(directory);
        if (files.isEmpty()) {
            return 0;
        }
        Path target = unusedName(archive.apply(context).toAbsolutePath());
        Files.createDirectories(target.getParent());
        Path part = target.resolveSibling(target.getFileName() + ".part");
        zip(directory, files, part);
        Files.move(part, target, StandardCopyOption.ATOMIC_MOVE);
        for (Path file : files) {
            Files.delete(file);
        }
        deleteEmptyDirectories(directory);
        log.info("Moved {} files of {} to {}", files.size(), directory, target);
        return files.size();
    }

    /** Links are left out: what they point to does not belong to the directory. */
    private static List<Path> filesIn(Path directory) throws IOException {
        if (!Files.isDirectory(directory)) {
            return List.of();
        }
        try (Stream<Path> paths = Files.walk(directory)) {
            return paths.filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                    .sorted()
                    .toList();
        }
    }

    /** The name for the next archive, so that none is ever overwritten. */
    private static Path unusedName(Path wanted) {
        return numbered(wanted, existingArchives(wanted).size() + 1);
    }

    /** The archives written under this name so far, oldest first: {@code day.zip}, {@code day-2.zip} and so on. */
    static List<Path> existingArchives(Path first) {
        List<Path> archives = new ArrayList<>();
        for (Path next = first; Files.exists(next); next = numbered(first, archives.size() + 1)) {
            archives.add(next);
        }
        return archives;
    }

    /** {@code day.zip} for 1, {@code day-2.zip} for 2 and so on. */
    private static Path numbered(Path first, int number) {
        String name = first.getFileName().toString().replaceFirst("\\.zip$", "");
        return number == 1 ? first : first.resolveSibling(name + "-" + number + ".zip");
    }

    /** Names inside the archive are relative to the directory and use slashes on every system. */
    private static void zip(Path directory, List<Path> files, Path target) throws IOException {
        // Without a buffer, a zip file is written in tiny pieces, which takes long on network drives and in containers.
        try (OutputStream out = new BufferedOutputStream(Files.newOutputStream(target), BUFFER_SIZE);
                ZipOutputStream zip = new ZipOutputStream(out)) {
            for (Path file : files) {
                zip.putNextEntry(
                        new ZipEntry(directory.relativize(file).toString().replace('\\', '/')));
                Files.copy(file, zip);
                zip.closeEntry();
            }
        }
    }

    /** Works from the innermost directory outwards. One that has received a new file in the meantime stays. */
    private static void deleteEmptyDirectories(Path root) throws IOException {
        List<Path> directories;
        try (Stream<Path> paths = Files.walk(root)) {
            directories = paths.filter(Files::isDirectory)
                    .sorted(Comparator.reverseOrder())
                    .toList();
        }
        for (Path directory : directories) {
            try (Stream<Path> content = Files.list(directory)) {
                if (content.findAny().isPresent()) {
                    continue;
                }
            }
            Files.delete(directory);
        }
    }
}
