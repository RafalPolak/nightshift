package dev.nightshift.framework.io;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.math.BigDecimal;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.batch.infrastructure.item.ExecutionContext;
import org.springframework.batch.infrastructure.item.ItemStreamReader;

/** All input formats, above all with broken, truncated and hostile files. */
class FileFormatTest {

    record Item(@Width(3) String name, @Width(6) BigDecimal price) {}

    private static final RecordLayout<Item> LAYOUT = RecordLayout.of(Item.class);

    @TempDir
    Path directory;

    static Stream<Arguments> formats() {
        return Stream.of(
                Arguments.of(FileFormat.csv(), "name,price\na,1.10\nb,2\nc,3\n", 2),
                Arguments.of(FileFormat.fixedWidth(), "a    1.10\nb       2\nc       3\n", 1),
                Arguments.of(
                        FileFormat.json(),
                        "[{\"name\":\"a\",\"price\":1.10},{\"name\":\"b\",\"price\":2},{\"name\":\"c\",\"price\":3}]",
                        1),
                Arguments.of(
                        FileFormat.xml("i"),
                        "<r><i><name>a</name><price>1.10</price></i><i><name>b</name><price>2</price></i>"
                                + "<i><name>c</name><price>3</price></i></r>",
                        1));
    }

    @ParameterizedTest
    @MethodSource("formats")
    void readsRecordsWithTheirPositionAndContinuesAfterACheckpoint(FileFormat format, String content, int firstPosition)
            throws Exception {
        Path file = write(content, StandardCharsets.UTF_8);
        ExecutionContext checkpoint = new ExecutionContext();
        ItemStreamReader<RawRecord> reader = format.reader(file, LAYOUT);
        reader.open(checkpoint);
        RawRecord first = reader.read();
        reader.update(checkpoint);
        reader.close();
        assertThat(first.position()).isEqualTo(firstPosition);
        assertThat(LAYOUT.read(first.fields().get())).isEqualTo(new Item("a", new BigDecimal("1.10")));

        List<RawRecord> rest = readAll(format, file, checkpoint);

        assertThat(rest).extracting(RawRecord::position).containsExactly(firstPosition + 1L, firstPosition + 2L);
        assertThat(rest)
                .extracting(raw -> LAYOUT.read(raw.fields().get()).name())
                .containsExactly("b", "c");
    }

    /** What happens when a run is interrupted after its last record but before the step is recorded as completed. */
    @ParameterizedTest
    @MethodSource("formats")
    void continuesBehindTheLastRecord(FileFormat format, String content, int firstPosition) throws Exception {
        Path file = write(content, StandardCharsets.UTF_8);
        ExecutionContext checkpoint = new ExecutionContext();
        ItemStreamReader<RawRecord> reader = format.reader(file, LAYOUT);
        reader.open(checkpoint);
        while (reader.read() != null) {
            // until the reader has reported the end
        }
        reader.update(checkpoint);
        reader.close();

        assertThat(readAll(format, file, checkpoint)).isEmpty();
    }

    @Test
    void csvHandlesQuotesCommentSignsAndAByteOrderMark() throws Exception {
        Path file = write("\uFEFFname,price\n\"a,\"\"1\"\"\",1\n#b,2\n\"c,3\nd,4\n", StandardCharsets.UTF_8);

        List<RawRecord> records = readAll(FileFormat.csv(), file, new ExecutionContext());

        assertThat(records).extracting(RawRecord::text).containsExactly("\"a,\"\"1\"\"\",1", "#b,2", "\"c,3", "d,4");
        assertThat(records.get(0).fields().get()).containsEntry("name", "a,\"1\"");
        assertRejected(records.get(2), "MALFORMED_LINE");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "price,name\n1,a\n", "a,1\n"})
    void csvNeedsTheExpectedHeader(String content) throws Exception {
        Path file = write(content, StandardCharsets.UTF_8);

        assertThatThrownBy(() -> readAll(FileFormat.csv(), file, new ExecutionContext()))
                .rootCause()
                .hasMessageContaining("Unexpected header")
                .hasMessageContaining("name,price");
    }

    @Test
    void textInAnotherEncodingIsRejectedInsteadOfStoredGarbled() throws Exception {
        Path polish = write("name,price\nż,1\n", Charset.forName("windows-1250"));
        assertRejected(readAll(FileFormat.csv(), polish, new ExecutionContext()).getFirst(), "INVALID_ENCODING");

        Path withNul = write("name,price\na\0,1\n", StandardCharsets.UTF_8);
        assertRejected(
                readAll(FileFormat.csv(), withNul, new ExecutionContext()).getFirst(), "INVALID_ENCODING");
    }

    @ParameterizedTest
    @ValueSource(strings = {"a  1.1", "a    1.10 and more"})
    void fixedWidthLinesNeedTheirExactLength(String line) throws Exception {
        Path file = write(line + "\n", StandardCharsets.UTF_8);

        assertRejected(
                readAll(FileFormat.fixedWidth(), file, new ExecutionContext()).getFirst(), "MALFORMED_LINE");
    }

    /** With Spring Batch's own JSON reader, the first file ends after one record without any error. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "[{\"name\":\"a\"},null,{\"name\":\"b\"}]",
                "[{\"name\":\"a\"},{\"name\":\"b\"}",
                "[{\"name\":\"a\"},{\"name\":",
                "{\"name\":\"a\"}",
                "",
            })
    void brokenJsonStopsTheReaderInsteadOfCuttingOffTheFile(String content) throws Exception {
        Path file = write(content, StandardCharsets.UTF_8);

        assertThatThrownBy(() -> readAll(FileFormat.json(), file, new ExecutionContext()))
                .isInstanceOf(Exception.class);
    }

    @Test
    void jsonKeepsAmountsExactAndRejectsNestedValues() throws Exception {
        Path file = write(
                "[{\"name\":null,\"price\":0.1000000000000000055},{\"name\":\"a\",\"price\":{\"eur\":1}}]",
                StandardCharsets.UTF_8);

        List<RawRecord> records = readAll(FileFormat.json(), file, new ExecutionContext());

        assertThat(records.get(0).fields().get())
                .containsEntry("name", null)
                .containsEntry("price", "0.1000000000000000055");
        assertRejected(records.get(1), "INVALID_PRICE");
    }

    @Test
    void brokenXmlStopsTheReader() throws Exception {
        Path file = write("<r><i><name>a</name></i><i><name>b</na", StandardCharsets.UTF_8);

        assertThatThrownBy(() -> readAll(FileFormat.xml("i"), file, new ExecutionContext()))
                .isInstanceOf(Exception.class);
    }

    @Test
    void xmlDoesNotRevealOtherFilesThroughEntities() throws Exception {
        Path other = Files.writeString(directory.resolve("other.txt"), "top-secret");
        Path file = write(
                "<!DOCTYPE r [<!ENTITY x SYSTEM \"" + other.toUri() + "\">]><r><i><name>&x;</name></i></r>",
                StandardCharsets.UTF_8);

        StringWriter outcome = new StringWriter();
        try {
            outcome.write(
                    readAll(FileFormat.xml("i"), file, new ExecutionContext()).toString());
        } catch (Exception refused) {
            refused.printStackTrace(new PrintWriter(outcome));
        }

        assertThat(outcome.toString()).isNotEmpty().doesNotContain("top-secret");
    }

    @Test
    void xmlDescribesARecordByItsFields() throws Exception {
        Path file = write("<r>\n <i>\n  <name>a<b>1</b></name>\n  <price/>\n </i>\n</r>", StandardCharsets.UTF_8);

        assertThat(readAll(FileFormat.xml("i"), file, new ExecutionContext()))
                .singleElement()
                .extracting(RawRecord::text)
                .isEqualTo("name=a1; price=");
    }

    @Test
    void checksumsMatchTheStandardTool() throws Exception {
        assertThat(Checksums.sha256(write("abc", StandardCharsets.UTF_8)))
                .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
        assertThatThrownBy(() -> Checksums.sha256(directory.resolve("missing"))).hasMessageContaining("missing");
    }

    private Path write(String content, Charset charset) throws IOException {
        return Files.writeString(directory.resolve("input"), content, charset);
    }

    private static void assertRejected(RawRecord raw, String reason) {
        assertThatExceptionOfType(RejectedRecordException.class)
                .isThrownBy(() -> raw.fields().get())
                .extracting(RejectedRecordException::reason)
                .isEqualTo(reason);
    }

    private static List<RawRecord> readAll(FileFormat format, Path file, ExecutionContext context) throws Exception {
        ItemStreamReader<RawRecord> reader = format.reader(file, LAYOUT);
        try {
            reader.open(context);
            List<RawRecord> records = new ArrayList<>();
            for (RawRecord raw = reader.read(); raw != null; raw = reader.read()) {
                records.add(raw);
            }
            return records;
        } finally {
            reader.close();
        }
    }
}
