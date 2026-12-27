package dev.nightshift.framework.io;

import java.nio.file.Path;
import org.springframework.batch.infrastructure.item.ItemStreamReader;

/**
 * How an input file is read. All formats deliver {@link RawRecord}s, so everything after the reader is the same for
 * every format. Files are read as UTF-8.
 */
public interface FileFormat {

    /**
     * Creates a restartable reader.
     *
     * @param layout names, order and widths of the expected fields
     */
    ItemStreamReader<RawRecord> reader(Path file, RecordLayout<?> layout);

    /** Comma-separated values with a header line that must match the layout. One record per line. */
    static FileFormat csv() {
        return csv(',');
    }

    /** The same with another separator, for example a semicolon. */
    static FileFormat csv(char delimiter) {
        return new CsvFormat(delimiter);
    }

    /** Lines without separators or header; every component of the record needs a {@link Width}. */
    static FileFormat fixedWidth() {
        return new FixedWidthFormat();
    }

    /** One JSON array of flat objects. */
    static FileFormat json() {
        return new JsonFormat();
    }

    /** @param element name of the XML element that holds one record, with one child element per field */
    static FileFormat xml(String element) {
        return new XmlFormat(element);
    }
}
