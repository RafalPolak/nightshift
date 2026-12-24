package dev.nightshift.app;

import dev.nightshift.app.files.InboxLayout;
import dev.nightshift.framework.params.BusinessDate;
import dev.nightshift.framework.params.RunParameters;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.cache.CacheManager;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.util.FileSystemUtils;

/** Prepares files and database for a test and runs jobs. */
public class Scenario {

    public static final BusinessDate DAY_1 = BusinessDate.of("2026-12-16");
    public static final BusinessDate DAY_2 = BusinessDate.of("2026-12-17");

    public static final String[] INTAKE = {"masterDataSyncJob", "storeFileIntakeJob"};
    public static final String[] IMPORTS = {"salesImportJob", "inventoryImportJob", "tenderImportJob"};
    public static final String[] RECONCILIATIONS = {"salesReconciliationJob", "inventoryReconciliationJob"};

    /** Set for all integration tests as {@code nightshift.data-directory}. */
    static final String DATA_DIRECTORY = "target/test-data";

    private static final Path SAMPLE_DATA = Path.of("..", "sample-data", "inbox");

    public final JdbcTemplate sql;
    public final Path data = Path.of(DATA_DIRECTORY);
    public final InboxLayout inbox;
    private final Map<String, Job> jobs;
    private final JobOperator operator;
    private final CacheManager caches;

    public Scenario(
            JdbcTemplate sql, InboxLayout inbox, Map<String, Job> jobs, JobOperator operator, CacheManager caches) {
        this.sql = sql;
        this.inbox = inbox;
        this.jobs = jobs;
        this.operator = operator;
        this.caches = caches;
    }

    /** Removes all files and all rows except those that come with the schema. */
    public Scenario reset() throws IOException {
        FileSystemUtils.deleteRecursively(data);
        Files.createDirectories(data);
        List<String> tables = sql.queryForList(
                "SELECT table_schema || '.' || table_name FROM information_schema.tables"
                        + " WHERE table_schema IN ('batch', 'ops', 'staging', 'central') AND table_type = 'BASE TABLE' AND table_name NOT IN ('tax_code', 'ledger_account')",
                String.class);
        sql.execute("TRUNCATE " + String.join(", ", tables));
        caches.getCacheNames()
                .forEach(name -> Objects.requireNonNull(caches.getCache(name)).clear());
        return this;
    }

    /** Puts the sample files of a day into the inbox. */
    public Scenario deliver(BusinessDate date) throws IOException {
        FileSystemUtils.copyRecursively(new InboxLayout(SAMPLE_DATA).day(date), inbox.day(date));
        return this;
    }

    public JobExecution run(String job, BusinessDate date) throws Exception {
        return operator.start(jobs.get(job), RunParameters.forDate(date));
    }

    public JobExecution rerun(String job, BusinessDate date, long number) throws Exception {
        return operator.start(jobs.get(job), RunParameters.rerun(date, number));
    }

    /** Runs jobs that are not expected to fail. */
    public Scenario runAll(BusinessDate date, String... names) throws Exception {
        for (String name : names) {
            JobExecution execution = run(name, date);
            if (execution.getStatus().isUnsuccessful()) {
                throw new AssertionError(name + " failed: " + execution.getAllFailureExceptions());
            }
        }
        return this;
    }

    /** Runs everything up to the posting of a day. */
    public Scenario post(BusinessDate date) throws Exception {
        return runAll(date, INTAKE)
                .runAll(date, IMPORTS)
                .runAll(date, RECONCILIATIONS)
                .runAll(date, "centralConsolidationJob");
    }

    public Path outbox(String file) {
        return data.resolve("outbox").resolve(file);
    }

    /** The expected output, for example {@code 2026-12-17/INTAKE_20261217.json}. It is part of the documentation. */
    public static Path expected(String file) {
        return Path.of("..", "docs", "example-output").resolve(file);
    }

    public List<String> query(String query, Object... arguments) {
        return sql.queryForList(query, String.class, arguments);
    }

    public static String exitCode(JobExecution execution) {
        return execution.getExitStatus().getExitCode();
    }

    public List<String> filesIn(Path directory) throws IOException {
        if (!Files.exists(directory)) {
            return List.of();
        }
        try (Stream<Path> files = Files.walk(directory)) {
            return files.filter(Files::isRegularFile)
                    .map(file -> directory.relativize(file).toString().replace('\\', '/'))
                    .sorted()
                    .toList();
        }
    }
}
