package dev.nightshift.framework.io;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.batch.infrastructure.item.Chunk;
import org.springframework.batch.infrastructure.item.ExecutionContext;
import org.springframework.batch.infrastructure.item.ItemStreamWriter;

/**
 * Writes a text file that appears under its final name only when it is complete and has passed its check.
 *
 * <p>The file is published in the last {@link #update} of the step, still inside the transaction. Listeners such as
 * {@code afterStep} come too late: by then Spring Batch has recorded the step as completed, so a crash at that point
 * would leave a completed step without its file. A restarted step writes the whole file again.
 */
public final class AtomicFileItemWriter<T> implements ItemStreamWriter<T> {

    /**
     * What surrounds the lines of a file.
     *
     * @param header first lines, before the column names
     * @param trailer last lines, made from the totals
     * @param check refuses the file by throwing an exception
     */
    public record Frame<T>(
            List<String> header, Function<ControlTotals<T>, List<String>> trailer, Consumer<ControlTotals<T>> check) {

        /** Nothing before or after the lines, and no check. */
        public static <T> Frame<T> none() {
            return new Frame<>(List.of(), totals -> List.of(), totals -> {});
        }
    }

    private static final Logger log = LoggerFactory.getLogger(AtomicFileItemWriter.class);

    private final Path target;
    private final Path part;
    private final LineFormat<T> format;
    private final Frame<T> frame;
    private final ControlTotals<T> totals;
    private final boolean checksum;
    private final BooleanSupplier inputExhausted;
    private @Nullable BufferedWriter out;

    /**
     * @param checksum whether to write a {@code .sha256} file next to the target
     * @param inputExhausted tells whether all items have been read, so that the file can be completed
     */
    public AtomicFileItemWriter(
            Path target,
            LineFormat<T> format,
            Frame<T> frame,
            ControlTotals<T> totals,
            boolean checksum,
            BooleanSupplier inputExhausted) {
        this.target = target;
        this.part = target.resolveSibling(target.getFileName() + ".part");
        this.format = format;
        this.frame = frame;
        this.totals = totals;
        this.checksum = checksum;
        this.inputExhausted = inputExhausted;
    }

    /** Starts a new temporary file. One that an interrupted run has left behind is overwritten. */
    @Override
    public void open(ExecutionContext executionContext) {
        try {
            Files.createDirectories(target.toAbsolutePath().getParent());
            out = Files.newBufferedWriter(part, StandardCharsets.UTF_8);
            writeLines(out, frame.header());
            String columnHeader = format.columnHeader();
            if (columnHeader != null) {
                writeLines(out, List.of(columnHeader));
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot create " + part, e);
        }
    }

    @Override
    public void write(Chunk<? extends T> chunk) throws IOException {
        for (T item : chunk) {
            writeLines(requireOpen(), List.of(format.line(item)));
            totals.add(item);
        }
    }

    /** Completes, checks and publishes the file once all items have been read. Does nothing before that. */
    @Override
    public void update(ExecutionContext executionContext) {
        if (out == null || !inputExhausted.getAsBoolean()) {
            return;
        }
        frame.check().accept(totals);
        try {
            writeLines(out, frame.trailer().apply(totals));
            out.close();
            out = null;
            if (checksum) {
                publishChecksum();
            }
            Files.move(part, target, StandardCopyOption.ATOMIC_MOVE);
            log.info("Published {} with {} lines", target, totals.lineCount());
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot publish " + target, e);
        }
    }

    /** Removes the temporary file of a run that has not come to its end. */
    @Override
    public void close() {
        if (out == null) {
            return;
        }
        try {
            out.close();
            Files.deleteIfExists(part);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot clean up " + part, e);
        } finally {
            out = null;
        }
    }

    /** The checksum comes first, so that whoever finds the file also finds its checksum. */
    private void publishChecksum() {
        AtomicFiles.write(
                target.resolveSibling(target.getFileName() + ".sha256"),
                Checksums.sha256(part) + "  " + target.getFileName() + "\n");
    }

    private BufferedWriter requireOpen() {
        if (out == null) {
            throw new IllegalStateException("Writer must be open before it can be written to");
        }
        return out;
    }

    /** A single line feed on every system, so that the same data always gives the same checksum. */
    private static void writeLines(BufferedWriter out, List<String> lines) throws IOException {
        for (String line : lines) {
            out.write(line);
            out.write('\n');
        }
    }
}
