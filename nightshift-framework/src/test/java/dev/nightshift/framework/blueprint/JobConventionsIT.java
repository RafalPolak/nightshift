package dev.nightshift.framework.blueprint;

import static dev.nightshift.framework.TestPlatform.DAY;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.nightshift.framework.TestPlatform;
import dev.nightshift.framework.observability.ExitStatuses;
import dev.nightshift.framework.params.BusinessDate;
import dev.nightshift.framework.params.RunParameters;
import dev.nightshift.framework.task.SqlTask;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.listener.JobExecutionListener;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.infrastructure.repeat.RepeatStatus;
import org.springframework.batch.infrastructure.support.transaction.ResourcelessTransactionManager;

/** What hand-written jobs and tasks can rely on. */
class JobConventionsIT {

    private TestPlatform platform;

    @BeforeEach
    void newPlatform() {
        platform = new TestPlatform(BatchSettings.defaults());
    }

    @Test
    void tasksRunInOrderAndReportTheirRows() throws Exception {
        SqlTask insert = new SqlTask(
                platform.jdbc,
                "INSERT INTO order_line VALUES (:businessDate, 'a', 'A1', 1, 1), (:businessDate, 'a', 'A2', 1, 1)",
                "DELETE FROM order_line WHERE business_date = :businessDate AND order_no = 'A2'");
        List<BusinessDate> seen = new ArrayList<>();

        JobExecution execution = platform.run(platform.job(new JobBlueprint(
                "taskJob", "", new TaskStep("insert", insert), new TaskStep("check", context -> {
                    seen.add(context.businessDate());
                    return platform.count("order_line");
                }))));

        assertThat(execution.getStatus()).isEqualTo(BatchStatus.COMPLETED);
        assertThat(execution.getStepExecutions())
                .extracting(step -> step.getStepName() + " " + step.getWriteCount())
                .containsExactlyInAnyOrder("taskJob.insert 3", "taskJob.check 1");
        assertThat(seen).containsExactly(DAY);
    }

    @Test
    void aFailedTaskLeavesNothingBehindAndCanBeRestarted() throws Exception {
        SqlTask task = new SqlTask(
                platform.jdbc,
                "INSERT INTO order_line VALUES (:businessDate, 'a', 'A1', 1, 1)",
                "INSERT INTO difference SELECT business_date, 'X', order_no, 1 / count(*) OVER (), 1 FROM order_line WHERE shop = 'b'"
                        + " UNION ALL SELECT :businessDate, 'X', 'none', 1 / (SELECT count(*) FROM order_line WHERE shop = 'b'), 1");
        Job job = platform.job(new JobBlueprint("taskJob", "", new TaskStep("insert", task)));

        assertThat(platform.run(job).getStatus()).isEqualTo(BatchStatus.FAILED);
        assertThat(platform.count("order_line")).isZero();
        platform.sql.update("INSERT INTO order_line VALUES ('2026-12-17', 'b', 'B1', 1, 1)");

        assertThat(platform.run(job).getStatus()).isEqualTo(BatchStatus.COMPLETED);
    }

    @Test
    void handWrittenJobsFollowTheSameConventions() throws Exception {
        JobConventions conventions = platform.factory.conventions();
        Job job = conventions
                .job("specialJob", "Special")
                .start(conventions.step(
                        "specialJob", "only", (execution, context) -> conventions.noop(execution.getStepName())))
                .build();

        assertThat(platform.run(job).getExitStatus().getExitCode()).isEqualTo("NOOP");
        assertThat(platform.run(job, RunParameters.rerun(DAY, 1)).getStatus()).isEqualTo(BatchStatus.COMPLETED);
    }

    @Test
    void flowsContinueAfterFindingsAndRepeatWhatLooksAtTheOutsideWorld() throws Exception {
        JobConventions conventions = platform.factory.conventions();
        AtomicInteger looked = new AtomicInteger();
        AtomicInteger worked = new AtomicInteger();
        Step look = JobConventions.repeatable(
                platform.factory.step("flowJob", new TaskStep("look", context -> looked.incrementAndGet())));
        Step work = platform.factory.step("flowJob", new TaskStep("work", context -> worked.incrementAndGet()));
        Step check = platform.factory.step("flowJob", new TaskStep("check", context -> {
            if (looked.get() < 2) {
                throw new IllegalStateException("not yet");
            }
            return 0;
        }));
        Job job = conventions
                .job("flowJob", "Flow")
                .flow(look)
                .on(JobConventions.ANY_COMPLETED)
                .to(work)
                .on(JobConventions.ANY_COMPLETED)
                .to(check)
                .end()
                .build();

        assertThat(look.getName()).isEqualTo("flowJob.look");
        assertThat(platform.run(job).getStatus()).isEqualTo(BatchStatus.FAILED);
        assertThat(platform.run(job).getStatus()).isEqualTo(BatchStatus.COMPLETED);
        assertThat(looked).hasValue(2);
        assertThat(worked).hasValue(1);
    }

    /** Whoever waits for the end of a job through the database reads its result at the same moment. */
    @Test
    void theResultIsVisibleAsSoonAsTheJobHasEnded() throws Exception {
        JobConventions conventions = platform.factory.conventions();
        Step findings = conventions.step(
                "slowJob",
                "findings",
                (execution, context) -> new StepBuilder(execution.getStepName(), platform.repository)
                        .tasklet(
                                (contribution, chunk) -> {
                                    contribution.setExitStatus(ExitStatuses.COMPLETED_WITH_DISCREPANCIES);
                                    return RepeatStatus.FINISHED;
                                },
                                new ResourcelessTransactionManager())
                        .build());
        List<String> seenByOthers = new ArrayList<>();
        Job job = conventions
                .job("slowJob", "Has a listener that takes its time")
                .listener(new JobExecutionListener() {
                    @Override
                    public void afterJob(JobExecution execution) {
                        seenByOthers.addAll(platform.sql.queryForList(
                                "SELECT exit_code FROM batch_job_execution WHERE end_time IS NOT NULL", String.class));
                    }
                })
                .start(findings)
                .next(platform.factory.step("slowJob", new TaskStep("last", context -> 0)))
                .build();

        platform.run(job);

        assertThat(seenByOthers).containsExactly("COMPLETED_WITH_DISCREPANCIES");
    }

    @Test
    void jobNamesAreUnique() {
        JobBlueprint blueprint = new JobBlueprint("taskJob", "Does nothing", new TaskStep("only", context -> 0));
        platform.job(blueprint);

        assertThatThrownBy(() -> platform.job(blueprint)).hasMessageContaining("already a job named taskJob");
        assertThat(platform.factory.conventions().descriptions()).containsOnly(Map.entry("taskJob", "Does nothing"));
    }
}
