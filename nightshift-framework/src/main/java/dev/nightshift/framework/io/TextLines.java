package dev.nightshift.framework.io;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.batch.infrastructure.item.file.FlatFileItemReader;
import org.springframework.batch.infrastructure.item.file.transform.FlatFileFormatException;
import org.springframework.batch.infrastructure.item.file.transform.LineTokenizer;
import org.springframework.core.io.FileSystemResource;

/** Reads a text file line by line. Shared by the CSV and the fixed-width format. */
final class TextLines extends FlatFileItemReader<RawRecord> {

    private final Path file;
    private final @Nullable String expectedHeader;
    private @Nullable String header;

    /** @param expectedHeader first line the file must have, or null when the file starts with data */
    TextLines(Path file, List<String> names, LineTokenizer tokenizer, @Nullable String expectedHeader) {
        super(
                new FileSystemResource(file),
                (line, number) -> new RawRecord(number, line, () -> split(line, names, tokenizer)));
        this.file = file;
        this.expectedHeader = expectedHeader;
        setName("lines");
        setEncoding(StandardCharsets.UTF_8.name());
        // By default lines starting with # are dropped without a trace.
        setComments(new String[0]);
        if (expectedHeader != null) {
            setLinesToSkip(1);
            setSkippedLinesCallback(line -> header = line);
        }
    }

    @Override
    protected void doOpen() throws Exception {
        super.doOpen();
        if (expectedHeader == null) {
            return;
        }
        String actual = header == null ? "" : header.replace("\uFEFF", "").strip();
        if (!actual.equals(expectedHeader)) {
            throw new IllegalStateException(
                    "Unexpected header in " + file + ": expected '" + expectedHeader + "' but found '" + actual + "'");
        }
    }

    /**
     * Runs only when the record is interpreted. By then its position is known, so a bad line is rejected and does not
     * stop the reader.
     */
    private static Map<String, @Nullable String> split(String line, List<String> names, LineTokenizer tokenizer) {
        // The decoder replaces bytes that are not valid UTF-8 instead of failing.
        if (line.indexOf('\uFFFD') >= 0 || line.indexOf('\0') >= 0) {
            throw new RejectedRecordException("INVALID_ENCODING", "The line contains characters that are not UTF-8");
        }
        try {
            String[] values = tokenizer.tokenize(line).getValues();
            Map<String, @Nullable String> fields = new HashMap<>();
            for (int i = 0; i < values.length; i++) {
                fields.put(names.get(i), values[i]);
            }
            return fields;
        } catch (FlatFileFormatException e) {
            throw new RejectedRecordException("MALFORMED_LINE", String.valueOf(e.getMessage()));
        }
    }
}
