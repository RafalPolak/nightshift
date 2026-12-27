package dev.nightshift.framework.io;

import java.nio.file.Path;
import java.util.List;
import org.springframework.batch.infrastructure.item.ItemStreamReader;
import org.springframework.batch.infrastructure.item.file.transform.FixedLengthTokenizer;
import org.springframework.batch.infrastructure.item.file.transform.Range;

/**
 * Fields at fixed positions, which follow from the {@link Width} of each component. Lines of another length are
 * rejected.
 */
record FixedWidthFormat() implements FileFormat {

    @Override
    public ItemStreamReader<RawRecord> reader(Path file, RecordLayout<?> layout) {
        List<Integer> widths = layout.widths();
        Range[] ranges = new Range[widths.size()];
        int start = 1;
        for (int i = 0; i < ranges.length; i++) {
            int end = start + widths.get(i) - 1;
            ranges[i] = new Range(start, end);
            start = end + 1;
        }
        FixedLengthTokenizer tokenizer = new FixedLengthTokenizer();
        tokenizer.setColumns(ranges);
        tokenizer.setNames(layout.names().toArray(String[]::new));
        return new TextLines(file, layout.names(), tokenizer, null);
    }
}
