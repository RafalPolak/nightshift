package dev.nightshift.framework.io;

import dev.nightshift.framework.params.RunContext;
import java.util.List;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcOperations;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;

/**
 * Writes records to a table. The SQL is derived from the record class.
 *
 * <p>With {@link #replacing}, a rerun first removes what an earlier run wrote. An upsert alone would leave rows behind
 * when the corrected input has fewer records than the original (ADR-0003).
 */
public final class TableWrite<T extends Record> {

    private static final Pattern IDENTIFIER = Pattern.compile("[a-z_][a-z0-9_]*(\\.[a-z_][a-z0-9_]*)?");

    private final String table;
    private final RecordLayout<T> layout;
    private final List<String> keyColumns;
    private final List<Match> replaced;
    private final @Nullable String versionColumn;

    private TableWrite(
            String table,
            RecordLayout<T> layout,
            List<String> keyColumns,
            List<Match> replaced,
            @Nullable String versionColumn) {
        this.table = identifier(table);
        this.layout = layout;
        this.keyColumns = keyColumns;
        this.replaced = replaced;
        this.versionColumn = versionColumn;
    }

    public static <T extends Record> TableWrite<T> insert(String table, Class<T> type) {
        return new TableWrite<>(table, RecordLayout.of(type), List.of(), List.of(), null);
    }

    /** Inserts new rows and updates existing ones. The table needs a unique index on exactly these columns. */
    public static <T extends Record> TableWrite<T> upsert(String table, Class<T> type, String... keyColumns) {
        RecordLayout<T> layout = RecordLayout.of(type);
        List<String> keys = List.of(keyColumns);
        if (keys.isEmpty() || !layout.columns().containsAll(keys)) {
            throw new IllegalArgumentException("Key columns " + keys + " must be columns of " + layout.columns());
        }
        return new TableWrite<>(table, layout, keys, List.of(), null);
    }

    /** Declares which rows belong to one run and are removed before that run is repeated. */
    public TableWrite<T> replacing(Match first, Match... others) {
        List<Match> matches = Stream.concat(Stream.of(first), Stream.of(others)).toList();
        return new TableWrite<>(table, layout, keyColumns, matches, versionColumn);
    }

    /**
     * Leaves a row alone when it has a higher value in this column than the record to be written. Processing an old
     * business date again then does not undo what later days have delivered.
     */
    public TableWrite<T> keepingNewer(String column) {
        if (keyColumns.isEmpty() || !layout.columns().contains(column)) {
            throw new IllegalArgumentException("Only an upsert can keep newer rows, and '" + column
                    + "' must be one of its columns " + layout.columns());
        }
        return new TableWrite<>(table, layout, keyColumns, replaced, column);
    }

    /** Removes the rows declared with {@link #replacing}; does nothing when there are none declared. */
    public int clear(NamedParameterJdbcOperations jdbc, RunContext context) {
        if (replaced.isEmpty()) {
            return 0;
        }
        String condition = replaced.stream()
                .map(match -> match.column() + " = :" + match.column())
                .collect(Collectors.joining(" AND "));
        MapSqlParameterSource values = new MapSqlParameterSource();
        replaced.forEach(match -> values.addValue(match.column(), match.value().apply(context)));
        return jdbc.update("DELETE FROM " + table + " WHERE " + condition, values);
    }

    public void write(NamedParameterJdbcOperations jdbc, List<? extends T> records) {
        if (records.isEmpty()) {
            return;
        }
        SqlParameterSource[] batch = records.stream()
                .map(record -> new MapSqlParameterSource(layout.sqlValues(record)))
                .toArray(SqlParameterSource[]::new);
        for (int count : jdbc.batchUpdate(sql(), batch)) {
            if (count == 0 && versionColumn == null) {
                throw new EmptyResultDataAccessException("A row was not written to " + table, 1);
            }
        }
    }

    String sql() {
        List<String> columns = layout.columns();
        String insert = "INSERT INTO " + table + " (" + String.join(", ", columns) + ") VALUES ("
                + columns.stream().map(column -> ":" + column).collect(Collectors.joining(", ")) + ")";
        if (keyColumns.isEmpty()) {
            return insert;
        }
        // Updating the keys as well keeps the statement valid when a table consists of key columns only.
        String upsert = insert + " ON CONFLICT (" + String.join(", ", keyColumns) + ") DO UPDATE SET "
                + columns.stream()
                        .map(column -> column + " = EXCLUDED." + column)
                        .collect(Collectors.joining(", "));
        return versionColumn == null
                ? upsert
                : upsert + " WHERE " + table + "." + versionColumn + " <= EXCLUDED." + versionColumn;
    }

    private static String identifier(String name) {
        if (!IDENTIFIER.matcher(name).matches()) {
            throw new IllegalArgumentException("Not a plain SQL identifier: " + name);
        }
        return name;
    }

    /** A column and the value it has for the rows of one run. */
    public record Match(String column, Function<RunContext, @Nullable Object> value) {

        public Match {
            identifier(column);
        }

        public static Match date(String column) {
            return new Match(column, context -> context.businessDate().value());
        }

        public static Match key(String column) {
            return new Match(column, RunContext::requireKey);
        }

        public static Match value(String column, Object value) {
            return new Match(column, context -> value);
        }
    }
}
