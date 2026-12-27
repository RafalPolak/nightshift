package dev.nightshift.framework.blueprint;

import static dev.nightshift.framework.TestPlatform.DAY;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import dev.nightshift.framework.TestPlatform;
import dev.nightshift.framework.fault.RetryLog;
import dev.nightshift.framework.io.Checksums;
import dev.nightshift.framework.io.FileFormat;
import dev.nightshift.framework.io.FileSource;
import dev.nightshift.framework.io.InputFile;
import dev.nightshift.framework.io.RejectedRecordException;
import dev.nightshift.framework.io.TableWrite;
import dev.nightshift.framework.io.TableWrite.Match;
import dev.nightshift.framework.io.Width;
import dev.nightshift.framework.observability.FailureReasons;
import dev.nightshift.framework.params.RunParameters;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.parameters.InvalidJobParametersException;
import org.springframework.batch.core.job.parameters.JobParametersBuilder;
import org.springframework.batch.core.launch.JobInstanceAlreadyCompleteException;
import org.springframework.batch.core.step.StepExecution;

/** The import from every side: formats, rejects, limits, restarts, reruns, partitions and database errors. */
class FileImportIT {

    enum Status {
        OPEN,
        VOID
    }

    record OrderInput(
            @Width(6) @NotNull String orderNo,
            @Width(5) @Positive int quantity,
            @Width(9) @NotNull BigDecimal price,
            @Width(4) Status status) {}

    record OrderLine(
            LocalDate businessDate, String shop, String orderNo, int quantity, BigDecimal price, Status status) {}

    private static final String HEADER = "orderNo,quantity,price,status\n";
    private static final RecordMapper<OrderInput, OrderLine> MAPPER = (input, context) -> input.status() == Status.VOID
            ? null
            : new OrderLine(
                    context.businessDate().value(),
                    context.requireKey(),
                    input.orderNo(),
                    input.quantity(),
                    input.price(),
                    input.status());
    private static final TableWrite<OrderLine> TARGET =
            TableWrite.insert("order_line", OrderLine.class).replacing(Match.date("business_date"), Match.key("shop"));

    @TempDir
    Path directory;

    private TestPlatform platform;

    @BeforeEach
    void platformWithChunksOfTwo() {
        platform = new TestPlatform(TestPlatform.settings(2, 10));
    }

    @Test
    void storesValidRecordsAndLeavesOutWhatTheMapperDrops() throws Exception {
        Path file = write("a.csv", HEADER + "A1,2,10.50,OPEN\nA2,1,3,VOID\n\nA3,4,0.10,\n");

        JobExecution execution = platform.run(job(FileFormat.csv(), file, MAPPER));

        assertThat(execution.getExitStatus().getExitCode()).isEqualTo("COMPLETED");
        assertThat(
                        platform.sql.queryForList(
                                "SELECT business_date::text d, shop, order_no, quantity, price::text p, status FROM order_line ORDER BY order_no"))
                .containsExactly(
                        row(
                                "d",
                                "2026-12-17",
                                "shop",
                                "a",
                                "order_no",
                                "A1",
                                "quantity",
                                2,
                                "p",
                                "10.50",
                                "status",
                                "OPEN"),
                        row(
                                "d",
                                "2026-12-17",
                                "shop",
                                "a",
                                "order_no",
                                "A3",
                                "quantity",
                                4,
                                "p",
                                "0.10",
                                "status",
                                null));
        StepExecution step = onlyStep(execution);
        assertThat(step.getReadCount()).isEqualTo(4);
        assertThat(step.getWriteCount()).isEqualTo(2);
        assertThat(step.getFilterCount()).isEqualTo(2);
    }

    static Stream<Arguments> formats() {
        return Stream.of(
                Arguments.of(FileFormat.csv(';'), "orderNo;quantity;price;status\n\"A;1\";2;10.50;OPEN\nA2;1;3;OPEN\n"),
                Arguments.of(FileFormat.fixedWidth(), "A;1   00002    10.50OPEN\nA2    00001     3.00OPEN\n"),
                Arguments.of(
                        FileFormat.json(),
                        "[{\"orderNo\":\"A;1\",\"quantity\":2,\"price\":10.50,\"status\":\"OPEN\"},"
                                + "{\"orderNo\":\"A2\",\"quantity\":1,\"price\":3,\"status\":\"OPEN\",\"extra\":true}]"),
                Arguments.of(
                        FileFormat.xml("order"),
                        "<orders><order><orderNo>A;1</orderNo><quantity>2</quantity><price>10.50</price>"
                                + "<status>OPEN</status></order><order><orderNo>A2</orderNo><quantity>1</quantity>"
                                + "<price>3</price><status>OPEN</status></order></orders>"));
    }

    @ParameterizedTest
    @MethodSource("formats")
    void everyFormatGivesTheSameResult(FileFormat format, String content) throws Exception {
        platform.run(job(format, write("a.txt", content), MAPPER));

        assertThat(platform.sql.queryForList(
                        "SELECT order_no || '/' || quantity || '/' || price FROM order_line ORDER BY 1", String.class))
                .containsExactly("A2/1/3.00", "A;1/2/10.50");
    }

    @Test
    void rejectsBadRecordsWithTheirPositionAndKeepsTheOthers() throws Exception {
        RecordMapper<OrderInput, OrderLine> mapper = (input, context) -> {
            if (input.orderNo().equals("X")) {
                throw new RejectedRecordException("UNKNOWN_ORDER", "No order X");
            }
            return MAPPER.map(input, context);
        };
        Path file = write(
                "a.csv",
                HEADER
                        + "A1,2,10.50,OPEN\n" // 2
                        + "A2,2\n" // 3 too few fields
                        + "A3,-2,1.00,OPEN\n" // 4 validation
                        + "A4,1,1e5,OPEN\n" // 5 conversion
                        + "X,1,1.00,OPEN\n" // 6 mapper
                        + "A1,3,1.00,OPEN\n" // 7 duplicate key, found by the database
                        + "A7,5000,1.00,OPEN\n" // 8 check constraint, found by the database
                        + "#9,1,1.00,OPEN\n" // 9 not a comment
                        + "A\"0,1,1.00,OPEN\n" // 10 unbalanced quote must not swallow line 11
                        + "B1,1,1.00,OPEN\n");

        JobExecution execution = platform.run(platform.job(new JobBlueprint(
                "importJob", "", step(FileFormat.csv(), file, mapper), new TaskStep("after", context -> 0))));

        assertThat(platform.sql.queryForList(
                        "SELECT source_position || ' ' || reason FROM reject_record ORDER BY source_position",
                        String.class))
                .containsExactly(
                        "3 MALFORMED_LINE",
                        "4 INVALID_QUANTITY",
                        "5 INVALID_PRICE",
                        "6 UNKNOWN_ORDER",
                        "7 DUPLICATE_RECORD",
                        "8 CONSTRAINT_VIOLATION",
                        "10 MALFORMED_LINE");
        assertThat(platform.sql.queryForMap("SELECT * FROM reject_record WHERE source_position = 3"))
                .containsEntry("raw_text", "A2,2")
                .containsEntry("source_file", "a.csv")
                .containsEntry("file_key", "a")
                .containsEntry("step_name", "load");
        assertThat(platform.sql.queryForList("SELECT order_no FROM order_line ORDER BY 1", String.class))
                .containsExactlyInAnyOrder("A1", "#9", "B1");
        assertThat(execution.getExitStatus().getExitCode()).isEqualTo("COMPLETED_WITH_SKIPS");
        assertThat(platform.meters
                        .counter("nightshift.rejects", "job", "importJob", "key", "a", "reason", "MALFORMED_LINE")
                        .count())
                .isEqualTo(2);
    }

    @Test
    void failsWhenTooManyRecordsAreRejected() throws Exception {
        platform = new TestPlatform(TestPlatform.settings(2, 2));
        Path file = write("a.csv", HEADER + "A1,1,1,OPEN\nA2,1,1,OPEN\nbad\nbad\nbad\n");

        JobExecution execution = platform.run(job(FileFormat.csv(), file, MAPPER));

        assertThat(execution.getStatus()).isEqualTo(BatchStatus.FAILED);
        assertThat(FailureReasons.of(execution)).startsWith("load: More than 2 records are unusable, the last one");
        assertThat(platform.count("order_line")).isEqualTo(2);
    }

    /** Otherwise a schedule that tries again every hour would let any broken file in, one portion after the other. */
    @Test
    void theLimitForRejectsCountsForTheFileAndNotForEachAttempt() throws Exception {
        platform = new TestPlatform(TestPlatform.settings(2, 2));
        Path file = write("a.csv", HEADER + "A1,1,1,OPEN\nbad\nA2,1,1,OPEN\nbad\nA3,1,1,OPEN\nbad\nA4,1,1,OPEN\n");
        Job job = job(FileFormat.csv(), file, MAPPER);
        assertThat(platform.run(job).getStatus()).isEqualTo(BatchStatus.FAILED);

        JobExecution restarted = platform.run(job);

        assertThat(restarted.getStatus()).isEqualTo(BatchStatus.FAILED);
        assertThat(FailureReasons.of(restarted)).startsWith("load: More than 2 records are unusable");
        assertThat(platform.count("order_line")).isEqualTo(2);
        assertThat(platform.run(job, RunParameters.rerun(DAY, 1)).getStatus())
                .as("a rerun starts from the beginning, but the file is as bad as before")
                .isEqualTo(BatchStatus.FAILED);
    }

    /** When a write fails, Spring Batch rolls the chunk back and processes its records a second time, one by one. */
    @Test
    void aRejectIsCountedOnceWhenItsChunkIsRepeated() throws Exception {
        platform = new TestPlatform(TestPlatform.settings(10, 10));
        Path file = write("a.csv", HEADER + "A1,1,1,OPEN\nbad\nA1,2,1,OPEN\nA3,1,1,OPEN\n");

        JobExecution execution = platform.run(job(FileFormat.csv(), file, MAPPER));

        assertThat(onlyStep(execution).getSkipCount()).isEqualTo(2);
        assertThat(platform.count("reject_record")).isEqualTo(2);
        for (String reason : List.of("MALFORMED_LINE", "DUPLICATE_RECORD")) {
            assertThat(platform.meters
                            .counter("nightshift.rejects", "job", "importJob", "key", "a", "reason", reason)
                            .count())
                    .as(reason)
                    .isEqualTo(1);
        }
    }

    @Test
    void importsOnlyTheContentThatWasApproved() throws Exception {
        Path file = write("a.csv", HEADER + "A1,1,1,OPEN\n");
        InputFile approved = new InputFile("a", file, FileFormat.csv(), Checksums.sha256(file));
        Job job = platform.job(new JobBlueprint(
                "importJob",
                "",
                FileImportStep.of("load", OrderInput.class, date -> List.of(approved), MAPPER, TARGET)));
        write("a.csv", HEADER + "B1,1,1,OPEN\n");

        JobExecution refused = platform.run(job);
        assertThat(refused.getStatus()).isEqualTo(BatchStatus.FAILED);
        assertThat(FailureReasons.of(refused)).startsWith("load: a.csv has changed since it was approved.");
        assertThat(platform.count("order_line")).isZero();
        write("a.csv", HEADER + "A1,1,1,OPEN\n");

        assertThat(platform.run(job).getStatus()).isEqualTo(BatchStatus.COMPLETED);
        assertThat(platform.count("order_line")).isEqualTo(1);
    }

    @Test
    void restartContinuesAfterTheLastCommittedChunk() throws Exception {
        AtomicBoolean broken = new AtomicBoolean(true);
        Path file = write("a.csv", HEADER + "A1,1,1,OPEN\nbad\nA3,1,1,OPEN\nbad\nA5,1,1,OPEN\n");
        Job job = job(FileFormat.csv(), file, failingFor("A5", broken));

        assertThat(platform.run(job).getStatus()).isEqualTo(BatchStatus.FAILED);
        assertThat(platform.count("order_line")).isEqualTo(2);
        broken.set(false);
        JobExecution restarted = platform.run(job);

        assertThat(restarted.getStatus()).isEqualTo(BatchStatus.COMPLETED);
        assertThat(onlyStep(restarted).getReadCount()).isEqualTo(1);
        assertThat(platform.count("order_line")).isEqualTo(3);
        assertThat(platform.count("reject_record")).isEqualTo(2);
    }

    @Test
    void refusesToContinueWithAReplacedFile() throws Exception {
        Path file = write("a.csv", HEADER + "A1,1,1,OPEN\nA2,1,1,OPEN\nA3,1,1,OPEN\n");
        Job job = job(FileFormat.csv(), file, failingFor("A3", new AtomicBoolean(true)));
        platform.run(job);

        write("a.csv", HEADER + "B1,1,1,OPEN\nB2,1,1,OPEN\nB3,1,1,OPEN\n");
        JobExecution restarted = platform.run(job);

        assertThat(restarted.getStatus()).isEqualTo(BatchStatus.FAILED);
        assertThat(restarted.getAllFailureExceptions())
                .anyMatch(e -> e.getMessage().contains("input has changed"));
        assertThat(platform.sql.queryForList("SELECT order_no FROM order_line ORDER BY 1", String.class))
                .containsExactly("A1", "A2");
    }

    @Test
    void rerunReplacesTheRowsAndRejectsOfItsOwnFileOnly() throws Exception {
        platform.sql.update(
                "INSERT INTO order_line VALUES ('2026-12-17', 'other', 'A1', 1, 1), ('2026-12-16', 'a', 'A1', 1, 1)");
        Path file = write("a.csv", HEADER + "A1,1,1,OPEN\nA2,1,1,OPEN\nbad\n");
        Job job = job(FileFormat.csv(), file, MAPPER);
        platform.run(job);

        write("a.csv", HEADER + "A1,7,1,OPEN\n");
        JobExecution rerun = platform.run(job, RunParameters.rerun(DAY, 1));

        assertThat(rerun.getExitStatus().getExitCode()).isEqualTo("COMPLETED");
        assertThat(platform.sql.queryForList(
                        "SELECT business_date || shop || order_no || quantity FROM order_line ORDER BY 1",
                        String.class))
                .containsExactly("2026-12-16aA11", "2026-12-17aA17", "2026-12-17otherA11");
        assertThat(platform.count("reject_record")).isZero();
    }

    @Test
    void refusesToProcessACompletedDayAgain() throws Exception {
        Job job = job(FileFormat.csv(), write("a.csv", HEADER + "A1,1,1,OPEN\n"), MAPPER);
        platform.run(job);

        assertThatThrownBy(() -> platform.run(job)).isInstanceOf(JobInstanceAlreadyCompleteException.class);
        assertThatThrownBy(() -> platform.run(
                        job,
                        new JobParametersBuilder()
                                .addString("businessDate", "2026-12-17")
                                .toJobParameters()))
                .isInstanceOf(InvalidJobParametersException.class);
    }

    @Test
    void repeatsAWriteAfterATemporaryDatabaseError() throws Exception {
        platform.sql.execute("ALTER SEQUENCE write_attempts RESTART");
        platform.sql.execute("""
                CREATE OR REPLACE FUNCTION fail_once() RETURNS trigger AS $$
                BEGIN
                    IF nextval('write_attempts') = 1 THEN
                        RAISE EXCEPTION 'simulated deadlock' USING ERRCODE = '40P01';
                    END IF;
                    RETURN NEW;
                END $$ LANGUAGE plpgsql""");
        platform.sql.execute(
                "CREATE TRIGGER fail_once BEFORE INSERT ON order_line FOR EACH ROW EXECUTE FUNCTION fail_once()");
        Path file = write("a.csv", HEADER + "A1,1,1,OPEN\nA2,1,1,OPEN\nA3,1,1,OPEN\n");

        List<String> warnings = new ArrayList<>();
        JobExecution execution =
                logging(RetryLog.class, warnings, () -> platform.run(job(FileFormat.csv(), file, MAPPER)));

        assertThat(execution.getExitStatus().getExitCode()).isEqualTo("COMPLETED");
        assertThat(platform.count("order_line")).isEqualTo(3);
        assertThat(onlyStep(execution).getRollbackCount()).isZero();
        assertThat(warnings)
                .as("a repetition that succeeds is visible nowhere else")
                .singleElement()
                .asString()
                .startsWith("Repetition 1 after a temporary error: ")
                .contains("simulated deadlock");
    }

    @Test
    void importsPartitionsIndependentlyAndRestartsOnlyTheFailedOne() throws Exception {
        AtomicBoolean broken = new AtomicBoolean(true);
        Map<String, String> loggedShops = new ConcurrentHashMap<>();
        RecordMapper<OrderInput, OrderLine> failing = failingFor("B3", broken);
        RecordMapper<OrderInput, OrderLine> mapper = (input, context) -> {
            loggedShops.put(
                    context.requireKey(), MDC.get("shop") + "/" + MDC.get("job") + "/" + MDC.get("businessDate"));
            return failing.map(input, context);
        };
        List<InputFile> files = List.of(
                input("a", HEADER + "A1,1,1,OPEN\nbad\nA3,1,1,OPEN\n"),
                input("b", HEADER + "B1,1,1,OPEN\nB2,1,1,OPEN\nB3,1,1,OPEN\n"),
                input("c", HEADER + "C1,1,1,OPEN\n"));
        Job job = platform.job(new JobBlueprint(
                "importJob",
                "",
                FileImportStep.of("load", OrderInput.class, date -> files, mapper, TARGET)
                        .partitionedBy("shop")));

        JobExecution failed = platform.run(job);
        assertThat(failed.getStatus()).isEqualTo(BatchStatus.FAILED);
        assertThat(FailureReasons.of(failed)).isEqualTo("load: b: simulated defect");
        assertThat(platform.count("order_line")).isEqualTo(5);
        broken.set(false);
        JobExecution restarted = platform.run(job);

        assertThat(restarted.getExitStatus().getExitCode()).isEqualTo("COMPLETED_WITH_SKIPS");
        assertThat(restarted.getStepExecutions())
                .extracting(StepExecution::getStepName)
                .containsExactlyInAnyOrder("importJob.load", "importJob.load:b");
        assertThat(platform.count("order_line")).isEqualTo(6);
        assertThat(platform.count("reject_record")).isEqualTo(1);
        assertThat(loggedShops)
                .containsEntry("a", "a/importJob/2026-12-17")
                .containsEntry("b", "b/importJob/2026-12-17")
                .containsEntry("c", "c/importJob/2026-12-17");
        assertThat(MDC.getCopyOfContextMap()).isNullOrEmpty();
    }

    @Test
    void endsAsNoopWhenAnOptionalFileIsMissing() throws Exception {
        FileImportStep<OrderInput, OrderLine> step = FileImportStep.of(
                        "load", OrderInput.class, date -> List.of(), MAPPER, TARGET)
                .whenPresent();

        JobExecution single = platform.run(platform.job(new JobBlueprint("singleJob", "", step)));
        JobExecution partitioned =
                platform.run(platform.job(new JobBlueprint("partitionedJob", "", step.partitionedBy("shop"))));
        JobExecution followed = platform.run(
                platform.job(new JobBlueprint("followedJob", "", step, new TaskStep("after", context -> 1))));

        assertThat(single.getExitStatus().getExitCode()).isEqualTo("NOOP");
        assertThat(partitioned.getExitStatus().getExitCode()).isEqualTo("NOOP");
        assertThat(followed.getExitStatus().getExitCode()).isEqualTo("COMPLETED");
    }

    static Stream<Arguments> unusableInputs() {
        InputFile missing = new InputFile("a", Path.of("does-not-exist.csv"), FileFormat.csv());
        return Stream.of(
                Arguments.of("No input file found", (FileSource) date -> List.of(), false),
                Arguments.of("No input file found", (FileSource) date -> List.of(), true),
                Arguments.of("does not exist", (FileSource) date -> List.of(missing), false),
                Arguments.of("use partitionedBy", (FileSource) date -> List.of(missing, missing), false),
                Arguments.of("More than one input file for a", (FileSource) date -> List.of(missing, missing), true));
    }

    @ParameterizedTest
    @MethodSource("unusableInputs")
    void failsInTheRegularWayWhenTheInputIsUnusable(String message, FileSource source, boolean partitioned)
            throws Exception {
        FileImportStep<OrderInput, OrderLine> step =
                FileImportStep.of("load", OrderInput.class, source, MAPPER, TARGET);
        Job job = platform.job(new JobBlueprint("importJob", "", partitioned ? step.partitionedBy("shop") : step));

        JobExecution execution = platform.run(job);

        assertThat(execution.getStatus()).isEqualTo(BatchStatus.FAILED);
        assertThat(onlyStep(execution).getStatus()).isEqualTo(BatchStatus.FAILED);
        assertThat(onlyStep(execution).getEndTime()).isNotNull();
        assertThat(execution.getAllFailureExceptions())
                .anyMatch(e -> e.getMessage().contains(message));
    }

    private static RecordMapper<OrderInput, OrderLine> failingFor(String orderNo, AtomicBoolean broken) {
        return (input, context) -> {
            if (broken.get() && input.orderNo().equals(orderNo)) {
                throw new IllegalStateException("simulated defect");
            }
            return MAPPER.map(input, context);
        };
    }

    private Job job(FileFormat format, Path file, RecordMapper<OrderInput, OrderLine> mapper) {
        return platform.job(new JobBlueprint("importJob", "Imports orders", step(format, file, mapper)));
    }

    private static FileImportStep<OrderInput, OrderLine> step(
            FileFormat format, Path file, RecordMapper<OrderInput, OrderLine> mapper) {
        return FileImportStep.of(
                "load", OrderInput.class, date -> List.of(new InputFile("a", file, format)), mapper, TARGET);
    }

    private InputFile input(String key, String content) throws IOException {
        return new InputFile(key, write(key + ".csv", content), FileFormat.csv());
    }

    private Path write(String name, String content) throws IOException {
        return Files.writeString(directory.resolve(name), content);
    }

    /** Runs something and collects what a class logs in the meantime. */
    private static <T> T logging(Class<?> source, List<String> messages, Callable<T> action) throws Exception {
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        Logger logger = (Logger) LoggerFactory.getLogger(source);
        appender.start();
        logger.addAppender(appender);
        try {
            return action.call();
        } finally {
            logger.detachAppender(appender);
            appender.list.forEach(event -> messages.add(event.getFormattedMessage()));
        }
    }

    private static StepExecution onlyStep(JobExecution execution) {
        assertThat(execution.getStepExecutions()).hasSize(1);
        return execution.getStepExecutions().iterator().next();
    }

    private static Map<String, Object> row(Object... pairs) {
        Map<String, Object> row = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            row.put((String) pairs[i], pairs[i + 1]);
        }
        return row;
    }
}
