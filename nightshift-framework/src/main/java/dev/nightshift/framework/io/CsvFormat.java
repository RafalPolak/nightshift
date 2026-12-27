package dev.nightshift.framework.io;

import java.nio.file.Path;
import java.util.List;
import org.springframework.batch.infrastructure.item.ItemStreamReader;
import org.springframework.batch.infrastructure.item.file.transform.DelimitedLineTokenizer;

/** Values separated by a character. Quotes work as usual, but a record cannot span several lines. */
record CsvFormat(char delimiter) implements FileFormat {

    @Override
    public ItemStreamReader<RawRecord> reader(Path file, RecordLayout<?> layout) {
        List<String> names = layout.names();
        DelimitedLineTokenizer tokenizer = new DelimitedLineTokenizer(String.valueOf(delimiter));
        tokenizer.setNames(names.toArray(String[]::new));
        return new TextLines(file, names, tokenizer, String.join(String.valueOf(delimiter), names));
    }
}
