package dev.nightshift.framework.io;

import java.util.List;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/** How a record is written as one line of text. */
public interface LineFormat<T> {

    /** Column names written once at the top, or null for formats without them. */
    default @Nullable String columnHeader() {
        return null;
    }

    /** The line without its line end. */
    String line(T item);

    /** Comma-separated values with a header line. Column names are the names of the components. */
    static <T extends Record> LineFormat<T> csv(Class<T> type) {
        RecordLayout<T> layout = RecordLayout.of(type);
        return new LineFormat<>() {
            @Override
            public String columnHeader() {
                return String.join(",", layout.names());
            }

            @Override
            public String line(T item) {
                return layout.texts(item).stream().map(LineFormat::quoted).collect(Collectors.joining(","));
            }
        };
    }

    /**
     * Pads every value to the {@link Width} of its component: numbers on the left, everything else on the right. A value
     * that is too long is an error, because cutting it off would change an amount or an identifier.
     */
    static <T extends Record> LineFormat<T> fixedWidth(Class<T> type) {
        RecordLayout<T> layout = RecordLayout.of(type);
        List<Integer> widths = layout.widths();
        List<Boolean> numeric = layout.numeric();
        return item -> {
            List<String> values = layout.texts(item);
            StringBuilder line = new StringBuilder();
            for (int i = 0; i < values.size(); i++) {
                String value = values.get(i);
                int padding = widths.get(i) - value.length();
                if (padding < 0) {
                    throw new IllegalArgumentException("'" + value + "' does not fit into " + widths.get(i)
                            + " characters of " + layout.names().get(i));
                }
                String spaces = " ".repeat(padding);
                line.append(numeric.get(i) ? spaces + value : value + spaces);
            }
            return line.toString();
        };
    }

    /** Quotes a value only if it would otherwise break the line apart. */
    private static String quoted(String value) {
        boolean special = value.chars().anyMatch(c -> c == ',' || c == '"' || c == '\n' || c == '\r');
        return special ? '"' + value.replace("\"", "\"\"") + '"' : value;
    }
}
