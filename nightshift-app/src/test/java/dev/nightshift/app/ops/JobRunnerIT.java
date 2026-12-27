package dev.nightshift.app.ops;

import static dev.nightshift.app.Scenario.DAY_1;
import static dev.nightshift.app.Scenario.DAY_2;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zaxxer.hikari.HikariDataSource;
import dev.nightshift.app.IntegrationTest;
import dev.nightshift.app.NightshiftApplication;
import dev.nightshift.app.Scenario;
import dev.nightshift.app.files.FileType;
import dev.nightshift.app.ops.ExecutionQueries.Execution;
import dev.nightshift.framework.params.BusinessDate;
import java.nio.file.Files;
import java.sql.Connection;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.beans.factory.annotation.Autowired;

/** Starting, continuing, stopping and repairing runs, also after crashes and in several processes. */
@IntegrationTest
class JobRunnerIT {

    private static final String JOB = "endOfDayCloseJob";
    private static final String BY = "test";

    @Autowired
    private Scenario scenario;

    @Autowired
    private JobRunner runner;

    @Autowired
    private RunLock lock;

    @Autowired
    private ExecutionQueries executions;

    @Autowired
    private HikariDataSource dataSource;

    @BeforeEach
    void bothDaysAreDelivered() throws Exception {
        scenario.reset().deliver(DAY_1).deliver(DAY_2);
    }

    /** Whatever a test has blocked is released, so that a failure does not make the following tests wait forever. */
    @AfterEach
    void acceptRunsAgain() throws Exception {
        release();
        runner.stop();
        runner.start();
    }

    private JobExecution run(String job, BusinessDate date, boolean rerun) throws InterruptedException {
        return runner.awaitEnd(runner.launch(job, date, rerun, BY));
    }

    @Test
    void runsADayAndRemembersWhoStartedIt() throws Exception {
        JobExecution ended = run(JOB, DAY_1, false);

        assertThat(ended.getStatus()).isEqualTo(BatchStatus.COMPLETED);
        List<Execution> all = executions.findLatest(DAY_1.value(), null, 50);
        assertThat(all).allMatch(execution -> BY.equals(execution.startedBy()));
        assertThat(all).extracting(Execution::job).contains(JOB, "masterDataSyncJob", "financeExportJob");
        assertThat(executions.findLatest(DAY_1.value(), JOB, 50))
                .extracting(Execution::id)
                .containsExactly(ended.getId());
        assertThat(executions.findLatest(DAY_2.value(), null, 50)).isEmpty();
        assertThat(lock.tryAcquire()).as("the lock is free again").hasValueSatisfying(RunLock.Held::release);
    }

    @Test
    void aCompletedDateNeedsARerunWhichGetsTheNextNumber() throws Exception {
        run(JOB, DAY_1, false);

        assertThatThrownBy(() -> runner.launch(JOB, DAY_1, false, BY))
                .isInstanceOf(JobRefusedException.class)
                .hasMessage(JOB + " has already completed for 2026-12-16. To process the date again, request a rerun.");
        // A rerun of a single job uses up number 1, so the end-of-day job and its children get number 2.
        assertThat(run("salesImportJob", DAY_1, true).getJobParameters().getLong("rerun"))
                .isEqualTo(1);
        JobExecution rerun = run(JOB, DAY_1, true);
        assertThat(rerun.getStatus()).isEqualTo(BatchStatus.COMPLETED);
        assertThat(rerun.getJobParameters().getLong("rerun")).isEqualTo(2);
        assertThat(run(JOB, DAY_2, false).getJobParameters().getLong("rerun")).isNull();
    }

    @Test
    void onlyOneJobRunsAtATime() throws Exception {
        RunLock.Held held = lock.tryAcquire().orElseThrow();
        try {
            assertThatThrownBy(() -> runner.launch(JOB, DAY_1, false, BY))
                    .hasMessageContaining("Another job is running");
        } finally {
            held.release();
        }
        assertThat(scenario.query("SELECT count(*) FROM batch.batch_job_execution"))
                .containsExactly("0");
        assertThat(run("masterDataSyncJob", DAY_1, false).getStatus()).isEqualTo(BatchStatus.COMPLETED);
    }

    @Test
    void theLockDisappearsWithItsConnection() throws Exception {
        RunLock.Held held = lock.tryAcquire().orElseThrow();
        String pid = pidOf(held.connection());
        assertThat(lock.tryAcquire()).isEmpty();

        scenario.sql.queryForObject("SELECT pg_terminate_backend(?::int)", Boolean.class, pid);

        awaitTrue(() -> lock.tryAcquire()
                .map(free -> {
                    free.release();
                    return true;
                })
                .orElse(false));
        assertThatThrownBy(held::release).hasMessageContaining("Releasing the run lock");
        assertThat(dataSource.getHikariPoolMXBean().getActiveConnections()).isZero();
    }

    @Test
    void refusesWhatMakesNoSense() {
        assertThatThrownBy(() -> runner.launch("noSuchJob", DAY_1, false, BY)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> runner.launch(JOB, BusinessDate.of("2999-01-01"), false, BY))
                .hasMessageContaining("is in the future");
        assertThatThrownBy(() -> runner.relaunch(123456, BY)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> runner.requestStop(123456)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> executions.get(123456)).isInstanceOf(NotFoundException.class);
        assertThat(lock.tryAcquire()).hasValueSatisfying(RunLock.Held::release);
    }

    @Test
    void continuesTheChosenExecutionOnce() throws Exception {
        Files.delete(scenario.inbox.headquartersFile(FileType.STORES, DAY_1));
        JobExecution failed = run(JOB, DAY_1, false);
        assertThat(failed.getStatus()).isEqualTo(BatchStatus.FAILED);
        assertThatThrownBy(() -> runner.requestStop(failed.getId())).hasMessageContaining("is not running");
        assertThat(executions
                        .findSteps(executions
                                .findLatest(DAY_1.value(), "masterDataSyncJob", 1)
                                .getFirst()
                                .id())
                        .getFirst()
                        .problem())
                .contains("No input file found for step stores on 2026-12-16");
        scenario.deliver(DAY_1);

        JobExecution continued = runner.awaitEnd(runner.relaunch(failed.getId(), BY));

        assertThat(continued.getStatus()).isEqualTo(BatchStatus.COMPLETED);
        assertThatThrownBy(() -> runner.relaunch(failed.getId(), BY))
                .hasMessage("Execution " + continued.getId()
                        + " is a later run of endOfDayCloseJob for 2026-12-16. Only the latest one can be continued.");
        assertThatThrownBy(() -> runner.relaunch(continued.getId(), BY)).hasMessageContaining("has already completed");
    }

    /** Otherwise the nightly schedule would revive an old failure after somebody has repaired the day by a rerun. */
    @Test
    void anOrdinaryStartContinuesTheLatestRunEvenIfItIsARerun() throws Exception {
        Files.delete(scenario.inbox.headquartersFile(FileType.STORES, DAY_1));
        JobExecution first = run(JOB, DAY_1, false);
        JobExecution rerun = run(JOB, DAY_1, true);
        assertThat(rerun.getStatus()).isEqualTo(BatchStatus.FAILED);
        scenario.deliver(DAY_1);

        JobExecution continued = run(JOB, DAY_1, false);

        assertThat(continued.getStatus()).isEqualTo(BatchStatus.COMPLETED);
        assertThat(continued.getJobInstance().getId())
                .isEqualTo(rerun.getJobInstance().getId());
        assertThatThrownBy(() -> runner.launch(JOB, DAY_1, false, BY)).hasMessageContaining("has already completed");
        assertThatThrownBy(() -> runner.relaunch(first.getId(), BY)).hasMessageContaining("is a later run");
    }

    /** What the database looks like after the process was killed, or the database itself, during the imports. */
    @ParameterizedTest
    @ValueSource(strings = {"STARTED", "UNKNOWN"})
    void repairsWhatACrashHasLeftBehind(String status) throws Exception {
        scenario.sql.execute(
                "CREATE OR REPLACE FUNCTION refuse_store() RETURNS trigger AS $$ BEGIN"
                        + " IF NEW.store_id = '0005' THEN RAISE EXCEPTION 'simulated defect'; END IF; RETURN NEW; END $$ LANGUAGE plpgsql");
        scenario.sql.execute(
                "CREATE TRIGGER refuse_store BEFORE INSERT ON staging.sales_line FOR EACH ROW EXECUTE FUNCTION refuse_store()");
        JobExecution crashed;
        try {
            crashed = run(JOB, DAY_1, false);
        } finally {
            scenario.sql.execute("DROP TRIGGER refuse_store ON staging.sales_line");
        }
        scenario.sql.update(
                "UPDATE batch.batch_step_execution SET status = ?, end_time = NULL WHERE status = 'FAILED'", status);
        scenario.sql.update(
                "UPDATE batch.batch_job_execution SET status = ?, end_time = NULL WHERE status = 'FAILED'", status);

        JobExecution continued = run(JOB, DAY_1, false);

        assertThat(continued.getStatus()).isEqualTo(BatchStatus.COMPLETED);
        assertThat(continued.getJobInstance().getId())
                .isEqualTo(crashed.getJobInstance().getId());
        assertThat(scenario.outbox("2026-12-16/EOD_SUMMARY_20261216.json"))
                .hasSameTextualContentAs(Scenario.expected("2026-12-16/EOD_SUMMARY_20261216.json"));
        assertThat(scenario.query("SELECT DISTINCT status FROM batch.batch_job_execution ORDER BY 1"))
                .containsExactly("COMPLETED", "FAILED");
    }

    @Test
    void aLostLockDoesNotLetASecondJobIn() throws Exception {
        JobExecution running = launchBlockedInImports();
        scenario.sql.queryForList("SELECT pg_terminate_backend(pid) FROM pg_locks WHERE locktype = 'advisory'");
        awaitTrue(() -> lock.tryAcquire()
                .map(free -> {
                    free.release();
                    return true;
                })
                .orElse(false));

        assertThatThrownBy(() -> runner.launch(JOB, DAY_2, false, BY)).hasMessageContaining("Another job is running");

        assertThat(releaseAndAwait(running).getStatus()).isEqualTo(BatchStatus.COMPLETED);
        assertThat(run(JOB, DAY_2, false).getStatus()).isEqualTo(BatchStatus.COMPLETED);
    }

    @Test
    void stopsARunningDayWithEverythingItHasStartedAndContinuesIt() throws Exception {
        JobExecution running = launchBlockedInImports();

        runner.requestStop(running.getId());
        assertThat(executions.get(running.getId()).status())
                .as("it is still running")
                .isEqualTo("STOPPING");
        assertThatThrownBy(() -> runner.launch(JOB, DAY_2, false, BY)).hasMessageContaining("Another job is running");
        JobExecution stopped = releaseAndAwait(running);

        assertThat(stopped.getStatus()).isEqualTo(BatchStatus.STOPPED);
        assertThat(scenario.query("SELECT status FROM ops.business_day")).containsExactly("INTAKE_DONE");
        assertThat(run(JOB, DAY_1, false).getStatus()).isEqualTo(BatchStatus.COMPLETED);
        assertThat(scenario.outbox("2026-12-16/GL_JOURNAL_20261216.dat"))
                .hasSameTextualContentAs(Scenario.expected("2026-12-16/GL_JOURNAL_20261216.dat"));
    }

    /** A stop that comes too late must not change the record of what has already been completed. */
    @Test
    void stoppingLeavesCompletedJobsAlone() throws Exception {
        JobExecution running = launchBlockedInImports();
        awaitTrue(
                () -> scenario.query("SELECT i.job_name FROM batch.batch_job_execution JOIN batch.batch_job_instance i"
                                + " USING (job_instance_id) WHERE status = 'COMPLETED'")
                        .containsAll(List.of("inventoryImportJob", "tenderImportJob")));

        runner.requestStop(running.getId());
        releaseAndAwait(running);

        assertThat(scenario.query("SELECT i.job_name || ' ' || status FROM batch.batch_job_execution"
                        + " JOIN batch.batch_job_instance i USING (job_instance_id) ORDER BY 1"))
                .containsExactly(
                        "endOfDayCloseJob STOPPED",
                        "inventoryImportJob COMPLETED",
                        "masterDataSyncJob COMPLETED",
                        "salesImportJob STOPPED",
                        "storeFileIntakeJob COMPLETED",
                        "tenderImportJob COMPLETED");
    }

    @Test
    void aShutdownLetsTheRunningJobReachACheckpoint() throws Exception {
        runner.stop();
        assertThatThrownBy(() -> runner.launch(JOB, DAY_1, false, BY)).hasMessageContaining("shutting down");
        assertThat(runner.isRunning()).isFalse();
        runner.start();
        JobExecution running = launchBlockedInImports();

        Thread shutdown = Thread.ofPlatform().start(runner::stop);
        awaitTrue(() -> executions.get(running.getId()).status().equals("STOPPING"));
        JobExecution stopped = releaseAndAwait(running);
        shutdown.join(Duration.ofSeconds(30));

        assertThat(shutdown.isAlive()).isFalse();
        assertThat(stopped.isRunning()).isFalse();
        runner.start();
        assertThat(run(JOB, DAY_1, false).getStatus()).isEqualTo(BatchStatus.COMPLETED);
    }

    @Test
    void theCommandLineRunsOneJobAndReportsItsSuccess() throws Exception {
        assertThat(command("run", JOB, "2026-12-16")).isEqualTo(JobCommand.COMPLETED);
        assertThat(command("run", JOB, "2026-12-16")).isEqualTo(JobCommand.REFUSED);
        assertThat(command("run", JOB, "2026-12-16", "--rerun")).isEqualTo(JobCommand.COMPLETED);
        assertThat(executions.findLatest(null, JOB, 5))
                .extracting(Execution::startedBy)
                .containsOnly("command line");

        Files.delete(scenario.inbox.headquartersFile(FileType.STORES, DAY_2));
        assertThat(command("run", "masterDataSyncJob", "2026-12-17")).isEqualTo(JobCommand.FAILED);
        long failed = executions.findLatest(null, null, 1).getFirst().id();
        scenario.deliver(DAY_2);
        assertThat(command("restart", String.valueOf(failed))).isEqualTo(JobCommand.COMPLETED);
        assertThat(command("restart", "123456")).isEqualTo(JobCommand.REFUSED);
    }

    private int command(String... words) throws InterruptedException {
        String[] args = new String[words.length + 4];
        System.arraycopy(words, 0, args, 0, words.length);
        args[words.length] = "--spring.datasource.url=" + dataSource.getJdbcUrl();
        args[words.length + 1] = "--spring.datasource.username=" + dataSource.getUsername();
        args[words.length + 2] = "--spring.datasource.password=" + dataSource.getPassword();
        args[words.length + 3] = "--nightshift.data-directory=" + scenario.data;
        return JobCommand.execute(NightshiftApplication.class, args);
    }

    // ---- a job that waits in the middle ----

    private @Nullable Connection blocker;

    /** Locks the staging table for sales, so that the import waits until {@link #releaseAndAwait}. */
    private JobExecution launchBlockedInImports() throws Exception {
        blocker = dataSource.getConnection();
        blocker.setAutoCommit(false);
        blocker.createStatement().execute("LOCK TABLE staging.sales_line IN ACCESS EXCLUSIVE MODE");
        JobExecution running = runner.launch(JOB, DAY_1, false, BY);
        awaitTrue(() -> scenario.query("SELECT step_name FROM batch.batch_step_execution WHERE status = 'STARTED'")
                .contains("salesImportJob.load:0001"));
        return running;
    }

    private JobExecution releaseAndAwait(JobExecution running) throws Exception {
        release();
        return runner.awaitEnd(running);
    }

    private void release() throws Exception {
        if (blocker != null) {
            blocker.rollback();
            blocker.setAutoCommit(true);
            blocker.close();
            blocker = null;
        }
    }

    private interface Condition {
        boolean holds() throws Exception;
    }

    private static void awaitTrue(Condition condition) throws Exception {
        Instant deadline = Instant.now().plusSeconds(20);
        while (!condition.holds()) {
            assertThat(Instant.now()).as("the condition is met in time").isBefore(deadline);
            Thread.sleep(25);
        }
    }

    private static String pidOf(Connection connection) throws Exception {
        try (var result = connection.createStatement().executeQuery("SELECT pg_backend_pid()")) {
            result.next();
            return result.getString(1);
        }
    }
}
