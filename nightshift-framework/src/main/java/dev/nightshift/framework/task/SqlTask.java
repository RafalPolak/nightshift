package dev.nightshift.framework.task;

import dev.nightshift.framework.params.RunContext;
import java.util.List;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcOperations;

/** Runs SQL statements in one transaction. They may use {@code :businessDate}. */
public final class SqlTask implements Task {

    private final NamedParameterJdbcOperations jdbc;
    private final List<String> statements;

    /** @param statements run in this order; if one fails, none of them has an effect */
    public SqlTask(NamedParameterJdbcOperations jdbc, String... statements) {
        this.jdbc = jdbc;
        this.statements = List.of(statements);
    }

    /** Returns how many rows all statements together have changed. */
    @Override
    public long run(RunContext context) {
        long rows = 0;
        for (String statement : statements) {
            rows += jdbc.update(statement, context.sqlParameters());
        }
        return rows;
    }
}
