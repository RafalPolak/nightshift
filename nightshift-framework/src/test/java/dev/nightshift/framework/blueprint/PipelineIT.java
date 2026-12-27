package dev.nightshift.framework.blueprint;

import static dev.nightshift.framework.TestPlatform.DAY;
import static org.assertj.core.api.Assertions.assertThat;

import dev.nightshift.framework.TestPlatform;
import dev.nightshift.framework.io.FileFormat;
import dev.nightshift.framework.io.InputFile;
import dev.nightshift.framework.io.RejectedRecordException;
import dev.nightshift.framework.io.TableWrite;
import dev.nightshift.framework.observability.FailureReasons;
import dev.nightshift.framework.params.RunParameters;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.StepExecution;
import org.springframework.core.task.SimpleAsyncTaskExecutor;

/** A job that runs other jobs, one after the other and side by side. */
class PipelineIT {

    record Line(String orderNo) {}

    record Row(LocalDate businessDate, String shop, String orderNo, int quantity, int price) {}

    private static final String PIPELINE = "pipelineJob";

    @TempDir
    Path directory;

    private final AtomicBoolean broken = new AtomicBoolean();
    private final AtomicInteger firstRuns = new AtomicInteger();
    private final AtomicInteger brokenRuns = new AtomicInteger();
    private TestPlatform platform;
    private Job first;
    private Job importing;
    private Job breaking;
    private Job pipeline;

    /** One child before two parallel ones; the import among them ends with rejects, the other one can be broken. */
    @BeforeEach
    void pipeline() throws Exception {
        platform = new TestPlatform(BatchSettings.defaults());
        Path file = Files.writeString(directory.resolve("a.csv"), "orderNo\nA1\nbad\n");
        first = task("firstJob", firstRuns);
        importing = platform.job(new JobBlueprint(
                "importingJob",
                "",
                FileImportStep.of(
                        "load",
                        Line.class,
                        date -> List.of(new InputFile("a", file, FileFormat.csv())),
                        (line, run) -> {
                            if (line.orderNo().equals("bad")) {
                                throw new RejectedRecordException("BAD", "bad");
                            }
                            return new Row(run.businessDate().value(), "a", line.orderNo(), 1, 1);
                        },
                        TableWrite.insert("order_line", Row.class))));
        breaking = platform.job(new JobBlueprint("breakingJob", "", new TaskStep("work", run -> {
            brokenRuns.incrementAndGet();
            if (broken.get()) {
                throw new IllegalStateException("simulated defect");
            }
            return 1;
        })));
        JobConventions conventions = platform.factory.conventions();
        pipeline = conventions
                .job(PIPELINE, "Runs the others")
                .start(child(first))
                .next(conventions.parallel(
                        PIPELINE, "together", new SimpleAsyncTaskExecutor("job-"), child(importing), child(breaking)))
                .next(platform.factory.step(PIPELINE, new TaskStep("last", run -> 1)))
                .build();
    }

    private Step child(Job job) {
        return platform.factory.conventions().childJob(PIPELINE, job, platform.operator);
    }

    private Job task(String name, AtomicInteger runs) {
        return platform.job(new JobBlueprint(name, "", new TaskStep("work", run -> runs.incrementAndGet())));
    }

    @Test
    void findingsOfAParallelChildDoNotStopThePipelineButAreReported() throws Exception {
        JobExecution execution = platform.run(pipeline);

        assertThat(execution.getStatus()).isEqualTo(BatchStatus.COMPLETED);
        assertThat(execution.getExitStatus().getExitCode()).isEqualTo("COMPLETED_WITH_SKIPS");
        assertThat(execution.getStepExecutions())
                .extracting(StepExecution::getStepName)
                .containsExactlyInAnyOrder(
                        "pipelineJob.firstJob",
                        "pipelineJob.together",
                        "pipelineJob.importingJob",
                        "pipelineJob.breakingJob",
                        "pipelineJob.last");
    }

    @Test
    void aRestartRunsOnlyWhatHasFailedAndWhatFollows() throws Exception {
        broken.set(true);
        JobExecution failed = platform.run(pipeline);
        assertThat(failed.getStatus()).isEqualTo(BatchStatus.FAILED);
        assertThat(FailureReasons.of(failed)).isEqualTo("breakingJob: work: simulated defect");
        assertThat(platform.count("order_line"))
                .as("the other branch was allowed to finish")
                .isEqualTo(1);

        broken.set(false);
        JobExecution restarted = platform.run(pipeline);

        assertThat(restarted.getStatus()).isEqualTo(BatchStatus.COMPLETED);
        assertThat(firstRuns).hasValue(1);
        assertThat(brokenRuns).hasValue(2);
        assertThat(platform.count("order_line")).isEqualTo(1);
    }

    @Test
    void aChildRepairedByHandCountsAsDone() throws Exception {
        broken.set(true);
        platform.run(pipeline);
        broken.set(false);
        platform.run(breaking);

        assertThat(platform.run(pipeline).getStatus()).isEqualTo(BatchStatus.COMPLETED);
        assertThat(brokenRuns).hasValue(2);
    }

    @Test
    void aChildThatRanBeforeIsRefusedUntilTheRerun() throws Exception {
        platform.run(first);

        JobExecution refused = platform.run(pipeline);

        assertThat(refused.getStatus()).isEqualTo(BatchStatus.FAILED);
        assertThat(refused.getAllFailureExceptions())
                .anyMatch(e ->
                        e.getMessage().contains("firstJob had already completed for 2026-12-17 before pipelineJob"));
        assertThat(platform.run(pipeline, RunParameters.rerun(DAY, 1)).getStatus())
                .isEqualTo(BatchStatus.COMPLETED);
    }

    /** Without the protection, PostgreSQL refuses some of these starts. */
    @Test
    void manyJobsCanStartAndContinueAtTheSameTime() throws Exception {
        List<Callable<JobExecution>> starts = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            AtomicBoolean fails = new AtomicBoolean(true);
            Job job = platform.job(new JobBlueprint("concurrentJob" + i, "", new TaskStep("work", run -> {
                if (fails.getAndSet(false)) {
                    throw new IllegalStateException("simulated defect");
                }
                return 1;
            })));
            starts.add(() -> {
                JobExecution failed = platform.run(job);
                assertThat(FailureReasons.of(failed)).isEqualTo("work: simulated defect");
                return platform.run(job);
            });
        }
        try (ExecutorService threads = Executors.newFixedThreadPool(8)) {
            for (Future<JobExecution> started : threads.invokeAll(starts)) {
                assertThat(started.get().getStatus()).isEqualTo(BatchStatus.COMPLETED);
            }
        }
    }
}
