package dev.nightshift.framework.fault;

import dev.nightshift.framework.io.TableWrite;
import dev.nightshift.framework.params.RunContext;
import java.util.List;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcOperations;

/** Saves rejects to a table whose columns match the components of {@link RejectedRecord}. */
public final class JdbcRejectSink implements RejectSink {

    private final NamedParameterJdbcOperations jdbc;
    private final String table;
    private final TableWrite<RejectedRecord> write;

    /** @param table needs a unique index on the columns that identify a position in a file, see the upsert below */
    public JdbcRejectSink(NamedParameterJdbcOperations jdbc, String table) {
        this.jdbc = jdbc;
        this.table = table;
        this.write = TableWrite.upsert(
                table,
                RejectedRecord.class,
                "business_date",
                "job_name",
                "step_name",
                "file_key",
                "source_file",
                "source_position");
    }

    @Override
    public void save(List<RejectedRecord> rejects) {
        write.write(jdbc, rejects);
    }

    @Override
    public void clear(Scope scope) {
        TableWrite.insert(table, RejectedRecord.class)
                .replacing(
                        TableWrite.Match.date("business_date"),
                        TableWrite.Match.key("file_key"),
                        TableWrite.Match.value("job_name", scope.jobName()),
                        TableWrite.Match.value("step_name", scope.stepName()))
                .clear(jdbc, new RunContext(scope.businessDate(), scope.fileKey()));
    }
}
