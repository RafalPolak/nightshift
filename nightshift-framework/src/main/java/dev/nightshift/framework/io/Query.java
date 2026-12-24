package dev.nightshift.framework.io;

import dev.nightshift.framework.params.RunContext;
import javax.sql.DataSource;
import org.springframework.batch.infrastructure.item.ItemStreamReader;
import org.springframework.batch.infrastructure.item.database.builder.JdbcCursorItemReaderBuilder;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterUtils;

/**
 * A query whose rows are read as a stream. The SQL may use {@code :businessDate} and {@code :key}.
 *
 * @param mapper turns a row into an item
 */
public record Query<T>(String sql, RowMapper<T> mapper) {

    /** Maps columns to the components of a record by name, {@code unit_price} to {@code unitPrice}. */
    public static <T extends Record> Query<T> of(String sql, Class<T> type) {
        return new Query<>(sql, new DataClassRowMapper<>(type));
    }

    /** Creates a reader that always starts at the first row; whoever uses it takes care of restarts. */
    public ItemStreamReader<T> reader(DataSource dataSource, RunContext context, int fetchSize) {
        MapSqlParameterSource values = new MapSqlParameterSource(context.sqlParameters());
        return new JdbcCursorItemReaderBuilder<T>()
                .dataSource(dataSource)
                .sql(NamedParameterUtils.substituteNamedParameters(sql, values))
                .queryArguments(
                        NamedParameterUtils.buildValueArray(NamedParameterUtils.parseSqlStatement(sql), values, null))
                .rowMapper(mapper)
                .fetchSize(fetchSize)
                // PostgreSQL loads the whole result into memory unless auto-commit is off.
                .connectionAutoCommit(false)
                .saveState(false)
                .build();
    }
}
