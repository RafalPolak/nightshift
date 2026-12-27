package dev.nightshift.framework.blueprint;

import static org.assertj.core.api.Assertions.assertThat;

import dev.nightshift.framework.TestPlatform;
import dev.nightshift.framework.io.Checksums;
import dev.nightshift.framework.io.LineFormat;
import dev.nightshift.framework.io.Query;
import dev.nightshift.framework.io.Width;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;

/** Exports with any number of rows, and with a check that fails. */
class ExportIT {

    record Line(@Width(4) String orderNo, @Width(8) BigDecimal price) {}

    private static final Query<Line> QUERY = Query.of(
            "SELECT order_no, price FROM order_line WHERE business_date = :businessDate ORDER BY order_no", Line.class);

    @TempDir
    Path outbox;

    private TestPlatform platform;

    @BeforeEach
    void platformWithChunksOfTwo() {
        platform = new TestPlatform(TestPlatform.settings(2, 0));
    }

    /** Covers an empty file, a partly filled last chunk, and a last chunk that is exactly full. */
    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2, 3, 4})
    void writesHeaderLinesAndTrailerForAnyNumberOfRows(int rows) throws Exception {
        insertRows(rows);

        JobExecution execution = platform.run(platform.job(new JobBlueprint("exportJob", "", journal())));

        assertThat(execution.getStatus()).isEqualTo(BatchStatus.COMPLETED);
        StringBuilder expected = new StringBuilder("H20261217\n");
        for (int i = 1; i <= rows; i++) {
            expected.append("A").append(i).append("     37.40\n");
        }
        expected.append("T")
                .append(rows)
                .append(" ")
                .append(new BigDecimal("37.40")
                        .multiply(BigDecimal.valueOf(rows))
                        .stripTrailingZeros()
                        .toPlainString())
                .append("\n");
        assertThat(target()).hasContent(expected.toString().strip());
        assertThat(Files.readString(outbox.resolve("day/journal_20261217.dat.sha256")))
                .isEqualTo(Checksums.sha256(target()) + "  journal_20261217.dat\n");
        assertThat(filesInOutbox()).containsExactly("journal_20261217.dat", "journal_20261217.dat.sha256");
    }

    @Test
    void publishesNothingWhenTheCheckFailsAndSucceedsOnRestart() throws Exception {
        insertRows(3);
        Job job = platform.job(new JobBlueprint("exportJob", "", journal().checkedBy(totals -> {
            if (totals.sum("price").compareTo(new BigDecimal("74.80")) != 0) {
                throw new IllegalStateException("Journal does not balance");
            }
        })));

        JobExecution failed = platform.run(job);

        assertThat(failed.getStatus()).isEqualTo(BatchStatus.FAILED);
        assertThat(filesInOutbox()).isEmpty();
        platform.sql.update("DELETE FROM order_line WHERE order_no = 'A3'");
        assertThat(platform.run(job).getStatus()).isEqualTo(BatchStatus.COMPLETED);
        assertThat(target()).hasContent("H20261217\nA1     37.40\nA2     37.40\nT2 74.8");
    }

    @Test
    void writesPlainCsvWithoutFrame() throws Exception {
        insertRows(1);
        ExportStep<Line> step = ExportStep.of(
                "write", QUERY, LineFormat.csv(Line.class), context -> outbox.resolve("day/journal_20261217.dat"));

        platform.run(platform.job(new JobBlueprint("exportJob", "", step)));

        assertThat(target()).hasContent("orderNo,price\nA1,37.40");
        assertThat(filesInOutbox()).containsExactly("journal_20261217.dat");
    }

    private ExportStep<Line> journal() {
        return ExportStep.of(
                        "write",
                        QUERY,
                        LineFormat.fixedWidth(Line.class),
                        context -> outbox.resolve(
                                "day/journal_" + context.businessDate().compact() + ".dat"))
                .withHeader(context -> List.of("H" + context.businessDate().compact()))
                .summing("price", Line::price)
                .withTrailer((context, totals) -> List.of("T" + totals.lineCount() + " "
                        + totals.sum("price").stripTrailingZeros().toPlainString()))
                .withChecksum();
    }

    private void insertRows(int rows) {
        for (int i = 1; i <= rows; i++) {
            platform.sql.update("INSERT INTO order_line VALUES ('2026-12-17', 'a', ?, 1, 37.40)", "A" + i);
        }
        platform.sql.update("INSERT INTO order_line VALUES ('2026-12-16', 'a', 'OLD', 1, 1)");
    }

    private Path target() {
        return outbox.resolve("day/journal_20261217.dat");
    }

    private List<String> filesInOutbox() throws IOException {
        try (Stream<Path> files = Files.list(outbox.resolve("day"))) {
            return files.map(file -> file.getFileName().toString()).sorted().toList();
        }
    }
}
