package dev.nightshift.framework.blueprint;

import dev.nightshift.framework.fault.RejectCollector;
import dev.nightshift.framework.fault.RejectSink;
import dev.nightshift.framework.fault.RejectSkipPolicy;
import dev.nightshift.framework.fault.RetryLog;
import dev.nightshift.framework.fault.SavepointItemWriter;
import dev.nightshift.framework.io.AtomicFileItemWriter;
import dev.nightshift.framework.io.ControlTotals;
import dev.nightshift.framework.io.InputFile;
import dev.nightshift.framework.io.RawRecord;
import dev.nightshift.framework.io.RecordLayout;
import dev.nightshift.framework.io.Sourced;
import dev.nightshift.framework.io.TableWrite;
import dev.nightshift.framework.observability.StepOutcomeListener;
import dev.nightshift.framework.params.BusinessDate;
import dev.nightshift.framework.params.RunContext;
import dev.nightshift.framework.recon.KeyedPair;
import dev.nightshift.framework.recon.MergeJoinItemReader;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.StepExecution;
import org.springframework.batch.core.step.builder.ChunkOrientedStepBuilder;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.infrastructure.item.ExecutionContext;
import org.springframework.batch.infrastructure.item.ItemWriter;
import org.springframework.batch.infrastructure.repeat.RepeatStatus;
import org.springframework.core.retry.RetryPolicy;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Turns step blueprints into Spring Batch steps.
 *
 * <p>This is the one place that decides how blueprints are carried out: chunks, restarts, rejects, repetitions and exit
 * statuses. Every job is affected by a change here (ADR-0001).
 */
final class StepAssembler {

    private final BatchPlatform platform;
    private final JobConventions conventions;

    StepAssembler(BatchPlatform platform, JobConventions conventions) {
        this.platform = platform;
        this.conventions = conventions;
    }

    /** The interface is sealed, so the compiler makes sure that no kind of step is forgotten here. */
    Step assemble(String jobName, StepBlueprint blueprint) {
        return switch (blueprint) {
            case FileImportStep<?, ?> step -> fileImport(jobName, step);
            case ReconciliationStep<?, ?, ?, ?> step ->
                conventions.step(
                        jobName, step.name(), (execution, context) -> reconciliation(step, execution, context));
            case ExportStep<?> step ->
                conventions.step(jobName, step.name(), (execution, context) -> export(step, execution, context));
            case TaskStep step ->
                conventions.step(jobName, step.name(), (execution, context) -> task(step, execution, context));
        };
    }

    // ---- file import ----

    /**
     * Without a partition label, the step imports its only file itself. With one, it hands each file to a worker step on
     * another thread. Files are looked up when the step runs, so a restart finds files that have arrived since.
     */
    private <I extends Record, O extends Record> Step fileImport(String jobName, FileImportStep<I, O> step) {
        if (step.partitionLabel() == null) {
            return conventions.step(jobName, step.name(), (execution, context) -> {
                List<InputFile> files = find(step, context.businessDate());
                if (files.size() > 1) {
                    throw new IllegalStateException("Expected one input file for step " + step.name() + " but found "
                            + files.size() + "; use partitionedBy to import several");
                }
                return files.isEmpty()
                        ? conventions.noop(execution.getStepName())
                        : importFile(jobName, step, files.getFirst(), execution, context);
            });
        }

        String name = jobName + "." + step.name();
        Step worker = new LateBoundStep(
                name,
                step.partitionLabel(),
                (execution, context) -> importFile(jobName, step, fileOf(step, context), execution, context),
                conventions::failing,
                platform.jobRepository());
        return conventions.step(jobName, step.name(), (execution, context) -> {
            List<InputFile> files = find(step, context.businessDate());
            return files.isEmpty()
                    ? conventions.noop(name)
                    : new StepBuilder(name, platform.jobRepository())
                            .partitioner(name, gridSize -> partitions(files))
                            .step(worker)
                            .taskExecutor(platform.partitionExecutor())
                            .listener(StepOutcomeListener.RECORDS)
                            .observationRegistry(platform.observations())
                            .build();
        });
    }

    /** @throws IllegalStateException when there is no file but the step needs one */
    private static List<InputFile> find(FileImportStep<?, ?> step, BusinessDate date) {
        List<InputFile> files = step.source().find(date);
        if (files.isEmpty() && !step.optional()) {
            throw new IllegalStateException("No input file found for step " + step.name() + " on " + date);
        }
        return files;
    }

    /** One partition per file. Only the key is saved with it; the worker looks the file up again. */
    private static Map<String, ExecutionContext> partitions(List<InputFile> files) {
        Map<String, ExecutionContext> partitions = new HashMap<>();
        for (InputFile file : files) {
            ExecutionContext context = new ExecutionContext(Map.of(RunContext.KEY_ATTRIBUTE, file.key()));
            if (partitions.put(file.key(), context) != null) {
                throw new IllegalStateException("More than one input file for " + file.key());
            }
        }
        return partitions;
    }

    /** Finds the file of a partition again, by the key that was saved with it. */
    private static InputFile fileOf(FileImportStep<?, ?> step, RunContext context) {
        return find(step, context.businessDate()).stream()
                .filter(file -> file.key().equals(context.key()))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("The input file of " + context.key() + " is gone"));
    }

    /**
     * The import of a single file. What happens to a record on its way:
     *
     * <ol>
     *   <li>The reader delivers it unparsed, with its position.
     *   <li>The processor splits, validates and maps it. A bad record is skipped here.
     *   <li>The writer stores the chunk behind a savepoint. If the database refuses a record, Spring Batch writes the
     *       chunk again one by one to find out which.
     *   <li>Rejects, checkpoint and records are committed together.
     * </ol>
     */
    private <I extends Record, O extends Record> Step importFile(
            String jobName, FileImportStep<I, O> step, InputFile file, StepExecution execution, RunContext run) {
        if (!Files.isRegularFile(file.path())) {
            throw new IllegalStateException("Input file " + file.path() + " does not exist");
        }
        RunContext context = run.withKey(file.key());
        String fileName = file.path().getFileName().toString();
        RecordLayout<I> layout = RecordLayout.of(step.inputType());
        RejectSink.Scope scope = new RejectSink.Scope(context.businessDate(), jobName, step.name(), file.key());
        RejectCollector<O> rejects = new RejectCollector<>(
                platform.rejectSink(),
                scope,
                fileName,
                execution.getJobExecution().getId(),
                conventions.rejects(),
                platform.meters());
        FirstStart firstStart = new FirstStart(
                fileName,
                file::checkedSha256,
                () -> inTransaction(() -> {
                    step.target().clear(platform.jdbc(), context);
                    platform.rejectSink().clear(scope);
                }));
        ItemWriter<Sourced<O>> writer = chunk -> step.target()
                .write(
                        platform.jdbc(),
                        chunk.getItems().stream().map(Sourced::value).toList());

        ChunkOrientedStepBuilder<RawRecord, Sourced<O>> builder =
                this.<RawRecord, Sourced<O>>chunk(execution).stream(firstStart).stream(rejects)
                        .reader(file.format().reader(file.path(), layout))
                        .processor(new ImportProcessor<>(layout, platform.validator(), step.mapper(), context))
                        .writer(new SavepointItemWriter<>(platform.transactionManager(), writer))
                        .skipPolicy(new RejectSkipPolicy(platform.settings().skipLimit(), rejects::rejectedBefore))
                        .skipListener(rejects);
        return repeatingWrites(builder).listener(StepOutcomeListener.RECORDS).build();
    }

    // ---- reconciliation ----

    /** Reads both sides side by side in the order of their keys, and stores only what the reconciler returns. */
    private <K extends Comparable<? super K>, L, R, D extends Record> Step reconciliation(
            ReconciliationStep<K, L, R, D> step, StepExecution execution, RunContext context) {
        int fetchSize = platform.settings().fetchSize();
        MergeJoinItemReader<K, L, R> reader = new MergeJoinItemReader<>(
                step.left().query().reader(platform.dataSource(), context, fetchSize),
                step.left().key(),
                step.right().query().reader(platform.dataSource(), context, fetchSize),
                step.right().key());
        TableWrite<D> target = step.target();
        FirstStart firstStart = new FirstStart(
                step.name(), () -> "query", () -> inTransaction(() -> target.clear(platform.jdbc(), context)));

        ChunkOrientedStepBuilder<KeyedPair<K, L, R>, D> builder = this.<KeyedPair<K, L, R>, D>chunk(execution).stream(
                        firstStart)
                .reader(reader)
                .processor(pair -> step.reconciler().reconcile(pair.key(), pair.left(), pair.right(), context))
                .writer(new SavepointItemWriter<>(
                        platform.transactionManager(), chunk -> target.write(platform.jdbc(), chunk.getItems())));
        return repeatingWrites(builder)
                .listener(StepOutcomeListener.DISCREPANCIES)
                .build();
    }

    // ---- export ----

    /** A restart writes the whole file again, so neither reader nor writer keeps a checkpoint. */
    private <T> Step export(ExportStep<T> step, StepExecution execution, RunContext context) {
        ExhaustionReader<T> reader = new ExhaustionReader<>(step.query()
                .reader(platform.dataSource(), context, platform.settings().fetchSize()));
        AtomicFileItemWriter<T> writer = new AtomicFileItemWriter<>(
                step.target().apply(context),
                step.format(),
                new AtomicFileItemWriter.Frame<>(
                        step.header().apply(context), totals -> step.trailer().apply(context, totals), step.check()),
                new ControlTotals<>(step.amounts()),
                step.checksum(),
                reader::isExhausted);
        return this.<T, T>chunk(execution)
                .reader(reader)
                .writer(writer)
                .listener(StepOutcomeListener.RECORDS)
                .build();
    }

    // ---- task ----

    /** The number the task returns appears as records written. */
    private Step task(TaskStep step, StepExecution execution, RunContext context) {
        return new StepBuilder(execution.getStepName(), platform.jobRepository())
                .tasklet(
                        (contribution, chunkContext) -> {
                            contribution.incrementWriteCount(step.task().run(context));
                            return RepeatStatus.FINISHED;
                        },
                        platform.transactionManager())
                .observationRegistry(platform.observations())
                .build();
    }

    // ---- shared ----

    /** What all chunk-oriented steps have in common. */
    private <A, B> ChunkOrientedStepBuilder<A, B> chunk(StepExecution execution) {
        return new StepBuilder(execution.getStepName(), platform.jobRepository())
                .<A, B>chunk(platform.settings().chunkSize())
                .transactionManager(platform.transactionManager())
                .observationRegistry(platform.observations());
    }

    /** Repeats a chunk after errors that may go away by themselves, such as a deadlock. */
    private <A, B> ChunkOrientedStepBuilder<A, B> repeatingWrites(ChunkOrientedStepBuilder<A, B> builder) {
        return builder.faultTolerant()
                .retryPolicy(RetryPolicy.builder()
                        .maxRetries(platform.settings().maxRetries())
                        .delay(platform.settings().retryDelay())
                        .includes(TransientDataAccessException.class)
                        .build())
                .retryListener(new RetryLog());
    }

    /** For work outside of a chunk. Spring Batch opens readers and writers without a transaction. */
    private void inTransaction(Runnable work) {
        new TransactionTemplate(platform.transactionManager()).executeWithoutResult(status -> work.run());
    }
}
