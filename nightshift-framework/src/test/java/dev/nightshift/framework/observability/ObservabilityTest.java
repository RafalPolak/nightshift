package dev.nightshift.framework.observability;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import dev.nightshift.framework.params.BusinessDate;
import dev.nightshift.framework.params.RunParameters;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.NoSuchFileException;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.ExitStatus;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.JobInstance;
import org.springframework.batch.core.job.parameters.JobParametersBuilder;
import org.springframework.batch.core.step.StepExecution;
import org.springframework.batch.infrastructure.item.ItemStreamException;

/** What appears in the log, and the outcome of jobs and steps. */
class ObservabilityTest {

    private final RejectTally rejects = new RejectTally();
    private final JobOutcomeListener outcome = new JobOutcomeListener(rejects, new SimpleMeterRegistry());
    private final ListAppender<ILoggingEvent> logged = new ListAppender<>();
    private final Logger logger = (Logger) LoggerFactory.getLogger(JobOutcomeListener.class);

    @BeforeEach
    void captureLog() {
        logged.start();
        logger.addAppender(logged);
    }

    @AfterEach
    void releaseLog() {
        logger.detachAppender(logged);
        MDC.clear();
    }

    private static JobExecution job(long id, String name, BatchStatus status) {
        JobExecution execution =
                new JobExecution(id, new JobInstance(1, name), RunParameters.forDate(BusinessDate.of("2026-12-17")));
        execution.setStatus(status);
        execution.setStartTime(LocalDateTime.of(2026, 12, 17, 23, 0, 0));
        execution.setEndTime(LocalDateTime.of(2026, 12, 17, 23, 0, 3, 200_000_000));
        return execution;
    }

    private static StepExecution step(JobExecution job, String name, String exitCode, long read, long skipped) {
        StepExecution step = new StepExecution(job.getStepExecutions().size() + 1L, name, job);
        step.setStatus(BatchStatus.COMPLETED);
        step.setExitStatus(new ExitStatus(exitCode));
        step.setReadCount(read);
        step.setWriteCount(read - skipped);
        step.setProcessSkipCount(skipped);
        job.addStepExecution(step);
        return step;
    }

    @Test
    void theFirstLineTellsWhatRunsForWhichDateAndWhoStartedIt() {
        JobExecution plain = job(42, "importJob", BatchStatus.STARTING);
        JobExecution rerun = new JobExecution(
                43,
                new JobInstance(2, "importJob"),
                new JobParametersBuilder(RunParameters.rerun(BusinessDate.of("2026-12-17"), 2))
                        .addString("startedBy", "api", false)
                        .toJobParameters());

        outcome.beforeJob(plain);
        outcome.beforeJob(rerun);

        assertThat(logged.list)
                .extracting(ILoggingEvent::getFormattedMessage)
                .containsExactly(
                        "importJob started [exec=42 date=2026-12-17]",
                        "importJob started [exec=43 date=2026-12-17] {rerun=2, startedBy=api}");
    }

    @Test
    void summaryAddsUpStepsButNotTheirPartitions() {
        JobExecution job = job(42, "importJob", BatchStatus.COMPLETED);
        step(job, "importJob.load", "COMPLETED_WITH_SKIPS", 5412, 12);
        step(job, "importJob.load:a", "COMPLETED_WITH_SKIPS", 5412, 12);
        step(job, "importJob.after", "COMPLETED", 0, 0);
        rejects.add(42, "UNKNOWN_SKU");
        rejects.add(42, "INVALID_PRICE");
        rejects.add(42, "INVALID_PRICE");

        JobOutcome.applyTo(job);
        outcome.afterJob(job);

        assertThat(logged.list).singleElement().satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.INFO);
            assertThat(event.getFormattedMessage())
                    .isEqualTo("importJob COMPLETED_WITH_SKIPS [exec=42 date=2026-12-17] 3.2s"
                            + " read=5412 written=5400 filtered=0 skipped=12 {INVALID_PRICE=2, UNKNOWN_SKU=1}");
        });
    }

    @ParameterizedTest
    @CsvSource({
        "COMPLETED, COMPLETED, COMPLETED",
        "NOOP, NOOP, NOOP",
        "NOOP, COMPLETED, COMPLETED",
        "COMPLETED_WITH_SKIPS, COMPLETED, COMPLETED_WITH_SKIPS",
        "COMPLETED_WITH_SKIPS, NOOP, COMPLETED_WITH_SKIPS",
        "COMPLETED_WITH_DISCREPANCIES, COMPLETED_WITH_SKIPS, COMPLETED_WITH_DISCREPANCIES",
    })
    void exitStatusTakesAllStepsIntoAccount(String first, String second, String expected) {
        JobExecution job = job(1, "importJob", BatchStatus.COMPLETED);
        step(job, "importJob.one", first, 1, 0);
        step(job, "importJob.two", second, 1, 0);

        JobOutcome.applyTo(job);

        assertThat(job.getExitStatus().getExitCode()).isEqualTo(expected);
    }

    @Test
    void aFailedJobKeepsItsExitStatusAndSaysHowToContinue() {
        JobExecution job = job(1, "importJob", BatchStatus.FAILED);
        job.setExitStatus(ExitStatus.FAILED);
        job.setEndTime(null);

        JobOutcome.applyTo(job);
        outcome.afterJob(job);

        assertThat(job.getExitStatus()).isEqualTo(ExitStatus.FAILED);
        assertThat(logged.list).singleElement().satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.ERROR);
            assertThat(event.getFormattedMessage())
                    .startsWith("importJob FAILED [exec=1 date=2026-12-17] - read=0")
                    .contains("see the log for the reason", "same parameters");
        });
    }

    private static void fail(StepExecution step, @Nullable Throwable cause) {
        step.setStatus(BatchStatus.FAILED);
        if (cause != null) {
            step.addFailureException(cause);
        }
        step.setExitStatus(new ExitStatus("FAILED", FailureReasons.of(step) + "\nat some.Class"));
    }

    @Test
    void namesTheReasonsOfAllFailedSteps() {
        JobExecution job = job(1, "importJob", BatchStatus.FAILED);
        step(job, "importJob.fine", "COMPLETED", 1, 0);
        fail(step(job, "importJob.second", "", 1, 0), new IllegalStateException("explained\nin two lines"));
        fail(
                step(job, "importJob.first", "", 1, 0),
                new IllegalStateException("outer", new NoSuchFileException("a.csv")));
        fail(step(job, "importJob.third", "", 1, 0), new NullPointerException());
        fail(step(job, "importJob.group", "", 1, 0), null);

        outcome.afterJob(job);

        assertThat(logged.list.getFirst().getFormattedMessage())
                .contains(
                        " - first: NoSuchFileException: a.csv; second: explained; third: NullPointerException - start");
    }

    @Test
    void aStepWithPartitionsNamesTheirReasonsButNotAllOfThem() {
        JobExecution job = job(1, "importJob", BatchStatus.FAILED);
        StepExecution load = step(job, "importJob.load", "", 5, 0);
        step(job, "importJob.load:0", "COMPLETED", 1, 0);
        for (int store = 5; store > 0; store--) {
            fail(step(job, "importJob.load:" + store, "", 1, 0), new ItemStreamException("bad file"));
        }
        fail(load, new IllegalStateException("a partition has failed"));

        assertThat(FailureReasons.of(job)).isEqualTo("load: 1: bad file; 2: bad file; 3: bad file; and 2 more");
    }

    @Test
    void stoppingAJobIsNoError() {
        outcome.afterJob(job(1, "importJob", BatchStatus.STOPPED));

        assertThat(logged.list)
                .singleElement()
                .extracting(ILoggingEvent::getLevel)
                .isEqualTo(Level.WARN);
    }

    @Test
    void aJobWithoutStepsKeepsItsExitStatus() {
        JobExecution job = job(1, "importJob", BatchStatus.COMPLETED);
        job.setExitStatus(ExitStatus.NOOP);
        job.setStartTime(null);

        JobOutcome.applyTo(job);
        outcome.afterJob(job);

        assertThat(job.getExitStatus()).isEqualTo(ExitStatus.NOOP);
    }

    @Test
    void nestedJobsAndStepsGiveTheOuterLoggingContextBack() {
        MDC.put("request", "r1");
        LogContextJobListener listener = new LogContextJobListener();
        JobExecution outer = job(1, "outerJob", BatchStatus.STARTED);
        JobExecution inner = job(2, "innerJob", BatchStatus.STARTED);

        listener.beforeJob(outer);
        listener.beforeJob(inner);
        assertThat(MDC.get("job")).isEqualTo("innerJob");
        try (LogContext ignored = LogContext.forStep(new StepExecution(1, "innerJob.load:a", inner), "shop", "a")) {
            assertThat(MDC.getCopyOfContextMap())
                    .containsEntry("step", "innerJob.load:a")
                    .containsEntry("shop", "a")
                    .containsEntry("jobExecutionId", "2")
                    .containsEntry("businessDate", "2026-12-17")
                    .containsEntry("request", "r1");
        }
        listener.afterJob(inner);

        assertThat(MDC.get("job")).isEqualTo("outerJob");
        assertThat(MDC.get("shop")).isNull();
        listener.afterJob(outer);
        listener.afterJob(outer);
        assertThat(MDC.getCopyOfContextMap()).isEqualTo(Map.of("request", "r1"));
    }

    @Test
    void stepOutcomeTellsWhetherToLookCloser() {
        JobExecution job = job(1, "importJob", BatchStatus.COMPLETED);
        StepExecution clean = step(job, "importJob.a", "COMPLETED", 5, 0);
        StepExecution skipped = step(job, "importJob.b", "COMPLETED", 5, 1);
        StepExecution failed = step(job, "importJob.c", "FAILED", 5, 1);
        failed.setStatus(BatchStatus.FAILED);

        assertThat(StepOutcomeListener.RECORDS.afterStep(clean)).isNull();
        assertThat(StepOutcomeListener.RECORDS.afterStep(skipped)).isEqualTo(ExitStatuses.COMPLETED_WITH_SKIPS);
        assertThat(StepOutcomeListener.RECORDS.afterStep(failed)).isNull();
        assertThat(StepOutcomeListener.DISCREPANCIES.afterStep(clean))
                .isEqualTo(ExitStatuses.COMPLETED_WITH_DISCREPANCIES);
        assertThat(Summary.counts(List.of(clean, skipped))).isEqualTo("read=10 written=9 filtered=0 skipped=1");
    }
}
