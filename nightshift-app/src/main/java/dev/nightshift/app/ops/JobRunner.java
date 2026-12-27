package dev.nightshift.app.ops;

import dev.nightshift.app.config.NightshiftProperties;
import dev.nightshift.framework.blueprint.JobConventions;
import dev.nightshift.framework.params.BusinessDate;
import dev.nightshift.framework.params.RunParameters;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.configuration.support.MapJobRegistry;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.JobExecutionException;
import org.springframework.batch.core.job.parameters.JobParameters;
import org.springframework.batch.core.job.parameters.JobParametersBuilder;
import org.springframework.batch.core.launch.JobInstanceAlreadyCompleteException;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.batch.core.launch.support.JobOperatorFactoryBean;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.context.SmartLifecycle;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * Runs jobs on request, one at a time, in the background.
 *
 * <p>Jobs share staging tables and files, so two of them at once could work with each other's half-finished data. The
 * end-of-day job starts others side by side, but knows which ones get along.
 */
@Service
public class JobRunner implements SmartLifecycle {

    /** A job parameter that tells who has started a run. It has no influence on the identity of the run. */
    static final String STARTED_BY = "startedBy";

    private static final Duration SHUTDOWN_PATIENCE = Duration.ofSeconds(50);
    private static final Duration LOCK_PATIENCE = Duration.ofSeconds(2);
    private static final Duration LOCK_POLLING = Duration.ofMillis(25);
    private static final Logger log = LoggerFactory.getLogger(JobRunner.class);

    private final Map<String, Job> jobs;
    private final Map<String, String> descriptions;
    private final JobRepository repository;
    private final JobOperator operator;
    private final RunLock lock;
    private final JdbcClient jdbc;
    private final Clock clock;
    private final ZoneId zone;

    /** Written under the lock of this object, and read without it by those who wait for the end of a run. */
    private volatile @Nullable Run latest;

    private volatile boolean acceptingRuns;

    JobRunner(
            Map<String, Job> jobs,
            JobConventions conventions,
            JobRepository repository,
            PlatformTransactionManager transactionManager,
            RunLock lock,
            JdbcClient jdbc,
            Clock clock,
            NightshiftProperties properties)
            throws Exception {
        this.jobs = jobs;
        this.descriptions = conventions.descriptions();
        this.repository = repository;
        this.lock = lock;
        this.jdbc = jdbc;
        this.clock = clock;
        this.zone = properties.zone();
        JobOperatorFactoryBean factory = new JobOperatorFactoryBean();
        factory.setJobRepository(repository);
        factory.setJobRegistry(new MapJobRegistry());
        factory.setTransactionManager(transactionManager);
        factory.setTaskExecutor(jobRun -> requireLatest().execute(jobRun));
        factory.afterPropertiesSet();
        this.operator = factory.getObject();
    }

    /** Names and descriptions of all jobs. */
    public Map<String, String> descriptions() {
        return descriptions;
    }

    /**
     * Starts a job for a business date and returns as soon as it runs. If the last run for that date has failed or was
     * stopped, it is continued. The last run can be a rerun; an older one that has failed is out of date and stays as it
     * is.
     *
     * @param rerun whether to process a date again that was already completed
     * @throws JobRefusedException when the job cannot run now
     */
    public JobExecution launch(String jobName, BusinessDate date, boolean rerun, String startedBy) {
        Job job = jobs.get(jobName);
        if (job == null) {
            throw new NotFoundException("There is no job named " + jobName);
        }
        LocalDate today = LocalDate.now(clock.withZone(zone));
        if (date.value().isAfter(today)) {
            throw new JobRefusedException(date + " is in the future");
        }
        return launch(
                job,
                () -> rerun
                        ? RunParameters.rerun(date, nextRerun(date))
                        : findLastRun(jobName, date)
                                .map(JobRunner::parametersToContinue)
                                .orElseGet(() -> RunParameters.forDate(date)),
                startedBy);
    }

    /** The parameters identify a run, so starting it with the same ones continues it. */
    private static JobParameters parametersToContinue(JobExecution last) {
        if (last.getStatus() != BatchStatus.COMPLETED) {
            log.info(
                    "Continuing {} after execution {}, which has ended as {}",
                    last.getJobInstance().getJobName(),
                    last.getId(),
                    last.getStatus());
        }
        return last.getJobParameters();
    }

    /**
     * Continues exactly this run, which can also be a rerun.
     *
     * @throws JobRefusedException when it is not the latest run of its date, or the job cannot run now
     */
    public JobExecution relaunch(long executionId, String startedBy) {
        JobExecution execution = require(executionId);
        String name = execution.getJobInstance().getJobName();
        BusinessDate date = BusinessDate.from(execution.getJobParameters());
        long last = findLastRun(name, date).orElse(execution).getId();
        if (last != executionId) {
            throw new JobRefusedException("Execution " + last + " is a later run of " + name + " for " + date
                    + ". Only the latest one can be continued.");
        }
        Job job = jobs.get(name);
        if (job == null) {
            throw new JobRefusedException("There is no job named " + name + " any more");
        }
        return launch(job, () -> parametersToContinue(require(executionId)), startedBy);
    }

    /**
     * Acquires the lock, repairs what a crash has left behind, and starts the job on a thread of its own.
     *
     * @param parameters asked for only when the lock is held, because a run that has just ended may change the answer
     */
    private synchronized JobExecution launch(Job job, Supplier<JobParameters> parameters, String startedBy) {
        if (!acceptingRuns) {
            throw new JobRefusedException("The application is shutting down");
        }
        RunLock.Held held = acquireLock();
        Run run = new Run(held);
        latest = run;
        try {
            recoverInterruptedRuns();
            return operator.start(
                    job,
                    new JobParametersBuilder(parameters.get())
                            .addString(STARTED_BY, startedBy, false)
                            .toJobParameters());
        } catch (JobInstanceAlreadyCompleteException e) {
            throw new JobRefusedException(job.getName() + " has already completed for "
                    + BusinessDate.from(parameters.get()) + ". To process the date again, request a rerun.");
        } catch (JobExecutionException e) {
            throw new JobRefusedException(String.valueOf(e.getMessage()));
        } finally {
            run.releaseUnlessStarted();
        }
    }

    /**
     * A job is recorded as ended shortly before it frees the lock. Somebody who starts the next job at once must not be
     * told that another one is running, so this moment is waited for.
     */
    private RunLock.Held acquireLock() {
        long deadline = System.nanoTime() + LOCK_PATIENCE.toNanos();
        Optional<RunLock.Held> held = tryAcquireLock();
        while (held.isEmpty() && System.nanoTime() < deadline && findRunning().isEmpty()) {
            LockSupport.parkNanos(LOCK_POLLING.toNanos());
            held = tryAcquireLock();
        }
        return held.orElseThrow(() -> new JobRefusedException("Another job is running. Only one can run at a time."));
    }

    /** A restart of the database frees the lock, even though a job of this process may still be running. */
    private Optional<RunLock.Held> tryAcquireLock() {
        return latest != null && latest.isRunning() ? Optional.empty() : lock.tryAcquire();
    }

    /**
     * Repairs what a crashed process has left behind. Whoever holds the lock knows that no other job is running, so runs
     * that are still recorded as running have died. Marked as failed, they can be continued.
     */
    private void recoverInterruptedRuns() {
        for (JobExecution execution : findRunning()) {
            log.warn(
                    "Execution {} of {} was interrupted without an end, probably by a crash. It is marked as failed.",
                    execution.getId(),
                    execution.getJobInstance().getJobName());
            operator.recover(execution);
        }
        markUnknownAsFailed("batch.batch_step_execution");
        int runs = markUnknownAsFailed("batch.batch_job_execution");
        if (runs > 0) {
            log.warn("Runs that had lost the database are marked as failed, so that they can be continued: {}", runs);
        }
    }

    /**
     * Spring Batch does not know how a transaction has ended when the database is lost, and then refuses to go on: data
     * and checkpoint might not match. Here both are committed in the same transaction, so they always do.
     */
    private int markUnknownAsFailed(String table) {
        return jdbc.sql("UPDATE " + table + " SET status = 'FAILED', exit_code = 'FAILED', version = version + 1"
                        + " WHERE status = 'UNKNOWN'")
                .update();
    }

    /**
     * Asks a running job to stop, together with everything it has started. It ends at its next checkpoint and can be
     * continued later.
     */
    public void requestStop(long executionId) {
        if (!require(executionId).isRunning()) {
            throw new JobRefusedException("Execution " + executionId + " is not running");
        }
        log.info("Asked execution {} to stop at its next checkpoint", executionId);
        stopAll();
    }

    /**
     * Marks all running executions in one statement. Running jobs notice it when they save their next checkpoint.
     *
     * <p>{@code JobOperator.stop} is not used on purpose. It writes back a copy read earlier, so a job that ends at the
     * same moment changes from completed to stopped and its day can no longer be continued. It also records a job as
     * stopped while it is still running.
     */
    private void stopAll() {
        jdbc.sql("UPDATE batch.batch_job_execution SET status = 'STOPPING', version = version + 1"
                        + " WHERE status IN ('STARTING', 'STARTED')")
                .update();
    }

    /** Waits until the latest run has ended and returns its result. */
    public JobExecution awaitEnd(JobExecution execution) throws InterruptedException {
        requireLatest().ended.await();
        return require(execution.getId());
    }

    /** Reads an execution with all its steps, as it is in the database now. */
    private JobExecution require(long executionId) {
        JobExecution execution = repository.getJobExecution(executionId);
        if (execution == null) {
            throw new NotFoundException("There is no execution " + executionId);
        }
        return execution;
    }

    private Run requireLatest() {
        if (latest == null) {
            throw new IllegalStateException("No job has been started");
        }
        return latest;
    }

    /** What is recorded as running. Whether it really is, only the lock can tell. */
    private List<JobExecution> findRunning() {
        return jdbc
                .sql("SELECT job_execution_id FROM batch.batch_job_execution"
                        + " WHERE status IN ('STARTING', 'STARTED', 'STOPPING') ORDER BY job_execution_id")
                .query(Long.class)
                .list()
                .stream()
                .map(this::require)
                .toList();
    }

    /** The latest run of a job for a date, reruns included. */
    private Optional<JobExecution> findLastRun(String jobName, BusinessDate date) {
        return jdbc.sql("""
                        SELECT e.job_execution_id
                        FROM batch.batch_job_execution e
                        JOIN batch.batch_job_instance i USING (job_instance_id)
                        JOIN batch.batch_job_execution_params d USING (job_execution_id)
                        WHERE i.job_name = :job AND d.parameter_name = 'businessDate' AND d.parameter_value = :date
                        ORDER BY e.job_execution_id DESC LIMIT 1""")
                .param("job", jobName)
                .param("date", date.toString())
                .query(Long.class)
                .optional()
                .map(this::require);
    }

    /** Numbers are counted per date and not per job, because the end-of-day job hands its number on to the others. */
    private long nextRerun(BusinessDate date) {
        return jdbc.sql("""
                        SELECT coalesce(max(CAST(r.parameter_value AS bigint)), 0) + 1
                        FROM batch.batch_job_execution_params r
                        JOIN batch.batch_job_execution_params d USING (job_execution_id)
                        WHERE r.parameter_name = 'rerun' AND d.parameter_name = 'businessDate'
                          AND d.parameter_value = :date""").param("date", date.toString()).query(Long.class).single();
    }

    // ---- lifecycle ----

    /** Called by Spring when the application is ready. */
    @Override
    public void start() {
        acceptingRuns = true;
    }

    /** Gives a running job the chance to end at a checkpoint before the application goes down. */
    @Override
    public void stop() {
        Run run;
        synchronized (this) {
            acceptingRuns = false;
            run = latest;
        }
        if (run == null || !run.isRunning()) {
            return;
        }
        log.info("Stopping the running job before shutdown");
        stopAll();
        try {
            if (!run.ended.await(SHUTDOWN_PATIENCE.toSeconds(), TimeUnit.SECONDS)) {
                log.warn("The job did not stop in time. It will be marked as failed when the next one starts.");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public boolean isRunning() {
        return acceptingRuns;
    }

    /** One run and the lock that comes with it. */
    private static final class Run {

        private final RunLock.Held held;
        private final CountDownLatch ended = new CountDownLatch(1);
        private boolean started;

        private Run(RunLock.Held held) {
            this.held = held;
        }

        /** The lock is released by the thread of the job, however the job ends. */
        private void execute(Runnable jobRun) {
            Thread.ofPlatform().name("job-run").start(() -> {
                try {
                    jobRun.run();
                } finally {
                    end();
                }
            });
            // Only now: if the thread cannot be started, the lock has to be released by the caller.
            started = true;
        }

        private boolean isRunning() {
            return ended.getCount() > 0;
        }

        /** For requests that were refused after the lock had been acquired. */
        private void releaseUnlessStarted() {
            if (!started) {
                end();
            }
        }

        /** Frees the lock first and then lets those go on who wait for the end, so that they can start the next job. */
        private void end() {
            try {
                held.release();
            } catch (DataAccessException e) {
                log.warn("The lock was lost during the run, probably because the database was restarted", e);
            } finally {
                ended.countDown();
            }
        }
    }
}
