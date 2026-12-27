package dev.nightshift.framework.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.nightshift.framework.params.BusinessDate;
import dev.nightshift.framework.params.RunContext;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Archives and their way back. No file may get lost, whatever goes wrong. */
class ArchiveTaskTest {

    private static final RunContext CONTEXT = new RunContext(BusinessDate.of("2026-12-17"), null);

    @TempDir
    Path root;

    private Path inbox;
    private Path archive;
    private ArchiveTask task;

    @BeforeEach
    void inboxWithTwoFiles() throws IOException {
        inbox = root.resolve("inbox/2026-12-17");
        archive = root.resolve("archive/2026-12-17.zip");
        Files.createDirectories(inbox.resolve("shop"));
        Files.writeString(inbox.resolve("top.csv"), "top");
        Files.writeString(inbox.resolve("shop/zażółć.csv"), "nested");
        task = new ArchiveTask(
                context -> root.resolve("inbox/" + context.businessDate()),
                context -> root.resolve("archive/" + context.businessDate() + ".zip"));
    }

    @Test
    void movesAllFilesIntoTheArchive() throws IOException {
        assertThat(task.run(CONTEXT)).isEqualTo(2);

        assertThat(contentOf(archive)).isEqualTo(Map.of("top.csv", "top", "shop/zażółć.csv", "nested"));
        assertThat(inbox).doesNotExist();
        assertThat(root.resolve("archive"))
                .isDirectoryNotContaining(file -> file.toString().endsWith(".part"));
    }

    @Test
    void neverOverwritesAnExistingArchive() throws IOException {
        task.run(CONTEXT);
        Files.createDirectories(inbox);
        Files.writeString(inbox.resolve("late.csv"), "late");
        task.run(CONTEXT);
        Files.createDirectories(inbox);
        Files.writeString(inbox.resolve("later.csv"), "later");
        task.run(CONTEXT);

        assertThat(contentOf(archive)).hasSize(2);
        assertThat(contentOf(root.resolve("archive/2026-12-17-2.zip"))).isEqualTo(Map.of("late.csv", "late"));
        assertThat(contentOf(root.resolve("archive/2026-12-17-3.zip"))).isEqualTo(Map.of("later.csv", "later"));
    }

    @Test
    void keepsTheFilesWhenTheArchiveCannotBeWritten() throws IOException {
        Files.writeString(root.resolve("archive"), "a file where the directory should be");

        assertThatThrownBy(() -> task.run(CONTEXT)).isInstanceOf(IOException.class);

        assertThat(inbox.resolve("top.csv")).exists();
        assertThat(inbox.resolve("shop/zażółć.csv")).exists();
    }

    @Test
    void doesNothingWithoutFiles() throws IOException {
        RunContext otherDay = new RunContext(BusinessDate.of("2026-12-18"), null);

        assertThat(task.run(otherDay)).isZero();
        assertThat(root.resolve("archive")).doesNotExist();
    }

    @Test
    void restoresWhatWasArchivedButKeepsNewerFiles() throws IOException {
        RestoreTask restore = new RestoreTask(context -> archive, context -> inbox);
        assertThat(restore.run(CONTEXT)).isZero();
        task.run(CONTEXT);
        Files.createDirectories(inbox);
        Files.writeString(inbox.resolve("top.csv"), "second");
        Files.writeString(inbox.resolve("late.csv"), "late");
        task.run(CONTEXT);
        Files.createDirectories(inbox);
        Files.writeString(inbox.resolve("late.csv"), "corrected");

        assertThat(restore.run(CONTEXT)).isEqualTo(2);

        assertThat(inbox.resolve("late.csv")).hasContent("corrected");
        assertThat(inbox.resolve("top.csv")).hasContent("second");
        assertThat(inbox.resolve("shop/zażółć.csv")).hasContent("nested");
        assertThat(archive).exists();
    }

    /**
     * Half a file would look newer than the archive, and the intact one would never come back. A defect can show itself
     * in two ways: compressed content cannot be unpacked any more, and stored content just has another checksum.
     */
    @ParameterizedTest
    @ValueSource(ints = {ZipEntry.DEFLATED, ZipEntry.STORED})
    void aDamagedArchiveIsNoticedAndLeavesNothingBehind(int method) throws IOException {
        Files.createDirectories(archive.getParent());
        Files.delete(inbox.resolve("top.csv"));
        byte[] content = new byte[10_000];
        new Random(1).nextBytes(content);
        ZipEntry entry = new ZipEntry("top.csv");
        entry.setMethod(method);
        CRC32 checksum = new CRC32();
        checksum.update(content);
        entry.setCrc(checksum.getValue());
        entry.setSize(content.length);
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(archive))) {
            zip.putNextEntry(entry);
            zip.write(content);
            zip.closeEntry();
        }
        // Destroys the beginning of the content, as a defect of the disk would. The directory of the archive is at its
        // end.
        byte[] bytes = Files.readAllBytes(archive);
        Arrays.fill(bytes, 40, 80, (byte) 0xFF);
        Files.write(archive, bytes);

        assertThatThrownBy(() -> new RestoreTask(context -> archive, context -> inbox).run(CONTEXT))
                .rootCause()
                .hasMessageContaining("2026-12-17.zip is damaged and cannot give back top.csv: ");

        assertThat(inbox.resolve("top.csv")).doesNotExist();
        assertThat(inbox.resolve("top.csv.part")).doesNotExist();
    }

    /** Archives packed by hand contain entries for their directories. */
    @Test
    void restoresArchivesThatWerePackedWithAnotherTool() throws IOException {
        Files.createDirectories(archive.getParent());
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(archive))) {
            zip.putNextEntry(new ZipEntry("0001/"));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("0001/late.csv"));
            zip.write("late".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }

        assertThat(new RestoreTask(context -> archive, context -> inbox).run(CONTEXT))
                .isEqualTo(1);
        assertThat(inbox.resolve("0001/late.csv")).hasContent("late");
    }

    @Test
    void refusesArchivesThatWouldWriteElsewhere() throws IOException {
        Files.createDirectories(archive.getParent());
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(archive))) {
            zip.putNextEntry(new ZipEntry("../../outside.txt"));
            zip.closeEntry();
        }

        assertThatThrownBy(() -> new RestoreTask(context -> archive, context -> inbox).run(CONTEXT))
                .hasMessageContaining("outside of its directory");
        assertThat(root.resolve("outside.txt")).doesNotExist();
    }

    private static Map<String, String> contentOf(Path zipFile) throws IOException {
        Map<String, String> content = new TreeMap<>();
        try (ZipFile zip = new ZipFile(zipFile.toFile())) {
            for (ZipEntry entry : zip.stream().toList()) {
                content.put(
                        entry.getName(), new String(zip.getInputStream(entry).readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        return content;
    }
}
