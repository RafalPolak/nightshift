package dev.nightshift.framework.fault;

import dev.nightshift.framework.io.RawRecord;
import dev.nightshift.framework.io.RejectedRecordException;
import dev.nightshift.framework.io.Sourced;
import dev.nightshift.framework.observability.RejectTally;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.batch.core.listener.SkipListener;
import org.springframework.batch.infrastructure.item.ExecutionContext;
import org.springframework.batch.infrastructure.item.ItemStream;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;

/**
 * Hands rejected records to the {@link RejectSink} together with the checkpoint.
 *
 * <p>Spring Batch reports a skip inside the chunk's transaction, which may still be rolled back when the write fails.
 * Rejects saved at that moment would be lost. They are kept here until {@link #update}, which runs right before the
 * commit.
 *
 * <p>Their number is part of the checkpoint, so that a restarted import knows how many there were before.
 */
public final class RejectCollector<O> implements SkipListener<RawRecord, Sourced<O>>, ItemStream {

    private static final Logger log = LoggerFactory.getLogger(RejectCollector.class);
    private static final int MAX_MESSAGE_LENGTH = 500;

    /** Where the number of rejects is kept in the execution context of the step. */
    private static final String COUNT = "nightshift.rejects";

    private final RejectSink sink;
    private final RejectSink.Scope scope;
    private final String sourceFile;
    private final long jobExecutionId;
    private final RejectTally tally;
    private final MeterRegistry meters;
    private final List<RejectedRecord> pending = new ArrayList<>();
    private long rejectedBefore;

    /**
     * @param scope the import step and the input file the rejects belong to
     * @param sourceFile name of the file, as people know it
     * @param tally counts the rejects for the summary line of the job
     */
    public RejectCollector(
            RejectSink sink,
            RejectSink.Scope scope,
            String sourceFile,
            long jobExecutionId,
            RejectTally tally,
            MeterRegistry meters) {
        this.sink = sink;
        this.scope = scope;
        this.sourceFile = sourceFile;
        this.jobExecutionId = jobExecutionId;
        this.tally = tally;
        this.meters = meters;
    }

    /** Finds out how many records were rejected by the attempts that this one continues. */
    @Override
    public void open(ExecutionContext executionContext) {
        rejectedBefore = executionContext.getLong(COUNT, 0);
    }

    /** Rejects of the same file in earlier attempts, not including those of this one. */
    public long rejectedBefore() {
        return rejectedBefore;
    }

    @Override
    public void onSkipInProcess(RawRecord item, Throwable failure) {
        reject(item, failure);
    }

    @Override
    public void onSkipInWrite(Sourced<O> item, Throwable failure) {
        reject(item.source(), failure);
    }

    @Override
    public void update(ExecutionContext executionContext) {
        if (pending.isEmpty()) {
            return;
        }
        sink.save(List.copyOf(pending));
        executionContext.putLong(COUNT, executionContext.getLong(COUNT, 0) + pending.size());
        for (RejectedRecord reject : pending) {
            tally.add(jobExecutionId, reject.reason());
            meters.counter(
                            "nightshift.rejects",
                            "job",
                            scope.jobName(),
                            "key",
                            scope.fileKey(),
                            "reason",
                            reject.reason())
                    .increment();
        }
        pending.clear();
    }

    /** Notes a reject. Each one is logged on level DEBUG only, because all of them are in the table anyway. */
    private void reject(RawRecord source, Throwable failure) {
        String reason = reasonOf(failure);
        String message = messageOf(failure);
        log.debug("Rejected {} at position {}: {} {}", sourceFile, source.position(), reason, message);
        pending.add(new RejectedRecord(
                scope.businessDate().value(),
                scope.jobName(),
                scope.stepName(),
                scope.fileKey(),
                sourceFile,
                source.position(),
                reason,
                message,
                storable(source.text()),
                jobExecutionId));
    }

    /**
     * Imports name their reasons themselves. The others were found by the database, by a unique index or a constraint.
     */
    private static String reasonOf(Throwable failure) {
        return switch (failure) {
            case RejectedRecordException rejected -> rejected.reason();
            case DuplicateKeyException duplicate -> "DUPLICATE_RECORD";
            default -> "CONSTRAINT_VIOLATION";
        };
    }

    /** Says what is wrong with a record, without technical details such as the SQL statement. */
    static String messageOf(Throwable failure) {
        String message = failure instanceof DataIntegrityViolationException violation
                ? describe(violation)
                : String.valueOf(failure.getMessage());
        message = storable(message);
        return message.length() <= MAX_MESSAGE_LENGTH ? message : message.substring(0, MAX_MESSAGE_LENGTH);
    }

    /**
     * Takes the message and its detail. The PostgreSQL driver puts the detail on a line of its own and labels it in the
     * language of the server, for example {@code Szczegóły: Key (id)=(1) already exists.}, so the label is left out.
     */
    private static String describe(DataIntegrityViolationException violation) {
        String[] lines =
                String.valueOf(violation.getMostSpecificCause().getMessage()).split("\\R", 3);
        return lines.length == 1 ? lines[0] : lines[0] + "; " + lines[1].strip().replaceFirst("^\\p{L}+: ", "");
    }

    /** PostgreSQL cannot store the NUL character, and saving a reject must never fail because of its content. */
    private static String storable(String text) {
        return text.replace('\0', '\uFFFD');
    }
}
