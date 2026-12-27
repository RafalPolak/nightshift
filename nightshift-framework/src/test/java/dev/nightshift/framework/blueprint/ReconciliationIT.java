package dev.nightshift.framework.blueprint;

import static dev.nightshift.framework.TestPlatform.DAY;
import static org.assertj.core.api.Assertions.assertThat;

import dev.nightshift.framework.TestPlatform;
import dev.nightshift.framework.io.Query;
import dev.nightshift.framework.io.TableWrite;
import dev.nightshift.framework.io.TableWrite.Match;
import dev.nightshift.framework.params.RunParameters;
import dev.nightshift.framework.recon.Reconciler;
import dev.nightshift.framework.recon.Tolerance;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.step.StepExecution;

/** Two queries compared by the generic step, with restarts and reruns. */
class ReconciliationIT {

    enum Kind {
        MISSING_LEFT,
        MISSING_RIGHT,
        AMOUNT
    }

    record Amount(String orderNo, BigDecimal amount) {}

    record Difference(
            LocalDate businessDate,
            Kind kind,
            String orderNo,
            @Nullable BigDecimal expected,
            @Nullable BigDecimal actual) {}

    private static final Tolerance TOLERANCE = Tolerance.absolute(new BigDecimal("0.50"));
    private static final Reconciler<String, Amount, Amount, Difference> RECONCILER = (key, left, right, run) -> {
        if (left == null) {
            return new Difference(run.businessDate().value(), Kind.MISSING_LEFT, key, null, right.amount());
        }
        if (right == null) {
            return new Difference(run.businessDate().value(), Kind.MISSING_RIGHT, key, left.amount(), null);
        }
        return TOLERANCE.accepts(left.amount(), right.amount())
                ? null
                : new Difference(run.businessDate().value(), Kind.AMOUNT, key, left.amount(), right.amount());
    };
    private static final String LEFT = "SELECT order_no, sum(price) AS amount FROM order_line"
            + " WHERE business_date = :businessDate AND shop = 'left' GROUP BY order_no ORDER BY order_no COLLATE \"C\"";
    private static final String RIGHT = LEFT.replace("'left'", "'right'");

    private TestPlatform platform;

    @BeforeEach
    void twoSourcesWithDifferences() {
        platform = new TestPlatform(TestPlatform.settings(2, 0));
        for (String row : List.of("left/A1/10", "left/A2/10", "left/A3/10", "left/a5/10", "left/B-1/10", "left/B1/1")) {
            insert(row);
        }
        for (String row : List.of(
                "right/A1/10.50", "right/A2/10.51", "right/A4/3", "right/a5/10", "right/B-1/10", "right/B1/1")) {
            insert(row);
        }
    }

    @Test
    void storesOnlyTheDifferences() throws Exception {
        JobExecution execution = platform.run(job(LEFT, RECONCILER));

        assertThat(differences())
                .containsExactly("A2 AMOUNT 10.00 10.51", "A3 MISSING_RIGHT 10.00 -", "A4 MISSING_LEFT - 3.00");
        assertThat(execution.getExitStatus().getExitCode()).isEqualTo("COMPLETED_WITH_DISCREPANCIES");
        StepExecution step = execution.getStepExecutions().iterator().next();
        assertThat(step.getReadCount()).isEqualTo(7);
        assertThat(step.getFilterCount()).isEqualTo(4);
        assertThat(step.getWriteCount()).isEqualTo(3);
        assertThat(platform.meters
                        .counter("nightshift.discrepancies", "job", "reconJob")
                        .count())
                .isEqualTo(3);
    }

    @Test
    void completesNormallyWhenEverythingMatches() throws Exception {
        JobExecution execution = platform.run(job(LEFT, (key, left, right, run) -> null));

        assertThat(execution.getExitStatus().getExitCode()).isEqualTo("COMPLETED");
    }

    @Test
    void restartNeitherLosesNorRepeatsAKey() throws Exception {
        AtomicBoolean broken = new AtomicBoolean(true);
        Job job = job(LEFT, (key, left, right, run) -> {
            if (broken.get() && key.equals("A4")) {
                throw new IllegalStateException("simulated defect");
            }
            return RECONCILER.reconcile(key, left, right, run);
        });

        assertThat(platform.run(job).getStatus()).isEqualTo(BatchStatus.FAILED);
        assertThat(differences()).containsExactly("A2 AMOUNT 10.00 10.51");
        broken.set(false);
        JobExecution restarted = platform.run(job);

        assertThat(restarted.getStatus()).isEqualTo(BatchStatus.COMPLETED);
        assertThat(restarted.getStepExecutions().iterator().next().getReadCount())
                .isEqualTo(5);
        assertThat(differences()).hasSize(3).doesNotHaveDuplicates();
    }

    @Test
    void rerunReplacesOnlyItsOwnKindOfDifference() throws Exception {
        platform.sql.update("INSERT INTO difference VALUES ('2026-12-17', 'OTHER_JOB', 'Z', 1, 1)");
        Job job = job(
                LEFT, (key, left, right, run) -> key.equals("A2") ? RECONCILER.reconcile(key, left, right, run) : null);
        platform.run(job);

        platform.run(job, RunParameters.rerun(DAY, 1));

        assertThat(differences()).containsExactly("A2 AMOUNT 10.00 10.51", "Z OTHER_JOB 1.00 1.00");
    }

    @Test
    void failsWhenASourceIsNotSortedTheWayJavaSorts() throws Exception {
        JobExecution execution = platform.run(job(LEFT.replace("COLLATE \"C\"", "COLLATE \"en-x-icu\""), RECONCILER));

        assertThat(execution.getStatus()).isEqualTo(BatchStatus.FAILED);
        assertThat(execution.getAllFailureExceptions())
                .anySatisfy(e -> assertThat(e).rootCause().hasMessageContaining("left source must be sorted"));
    }

    private Job job(String leftSql, Reconciler<String, Amount, Amount, Difference> reconciler) {
        return platform.job(new JobBlueprint(
                "reconJob",
                "",
                new ReconciliationStep<>(
                        "compare",
                        new ReconciliationStep.Side<>(Query.of(leftSql, Amount.class), Amount::orderNo),
                        new ReconciliationStep.Side<>(Query.of(RIGHT, Amount.class), Amount::orderNo),
                        reconciler,
                        TableWrite.insert("difference", Difference.class)
                                .replacing(Match.date("business_date"), Match.value("kind", "AMOUNT")))));
    }

    private void insert(String row) {
        String[] parts = row.split("/");
        platform.sql.update(
                "INSERT INTO order_line VALUES ('2026-12-17', ?, ?, 1, ?)",
                parts[0],
                parts[1],
                new BigDecimal(parts[2]));
    }

    private List<String> differences() {
        return platform.sql.queryForList(
                "SELECT order_no || ' ' || kind || ' ' || coalesce(expected::text, '-') || ' ' || coalesce(actual::text, '-')"
                        + " FROM difference ORDER BY order_no COLLATE \"C\"",
                String.class);
    }
}
