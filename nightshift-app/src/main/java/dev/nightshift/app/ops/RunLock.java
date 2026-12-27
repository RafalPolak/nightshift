package dev.nightshift.app.ops;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Optional;
import javax.sql.DataSource;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.stereotype.Component;

/**
 * Lets one job run at a time, no matter how many processes use the database.
 *
 * <p>The lock belongs to a database connection, which is kept open while the job runs. When the process dies,
 * PostgreSQL closes the connection and frees the lock, so it can never be left behind.
 */
@Component
class RunLock {

    /** Any number will do, as long as nothing else in this database uses it for an advisory lock. */
    private static final long KEY = 7_241_906_553_118L;

    private final DataSource dataSource;

    RunLock(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    /** Returns the lock, or nothing when somebody else holds it. */
    Optional<Held> tryAcquire() {
        try {
            Connection connection = dataSource.getConnection();
            boolean acquired = false;
            try {
                acquired = call(connection, "SELECT pg_try_advisory_lock(" + KEY + ")");
            } finally {
                if (!acquired) {
                    connection.close();
                }
            }
            return acquired ? Optional.of(new Held(connection)) : Optional.empty();
        } catch (SQLException e) {
            throw new UncategorizedSQLException("Acquiring the run lock", null, e);
        }
    }

    private static boolean call(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement();
                ResultSet result = statement.executeQuery(sql)) {
            return result.next() && result.getBoolean(1);
        }
    }

    /** The acquired lock. Whoever has it must release it, otherwise its connection is missing in the pool. */
    record Held(Connection connection) {

        /** @throws UncategorizedSQLException when the connection was lost, and the lock with it */
        void release() {
            try (connection) {
                call(connection, "SELECT pg_advisory_unlock(" + KEY + ")");
            } catch (SQLException e) {
                throw new UncategorizedSQLException("Releasing the run lock", null, e);
            }
        }
    }
}
