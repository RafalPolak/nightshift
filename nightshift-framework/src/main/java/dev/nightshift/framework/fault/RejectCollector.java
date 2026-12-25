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
 */
public final class RejectCollector<O> implements SkipListener<RawRecord, Sourced<O>>, ItemStream {

    private static final Logger log = LoggerFactory.getLogger(RejectCollector.class);
    private static final int MAX_MESSAGE_LENGTH = 500;

    private final RejectSink sink;
    private final RejectSink.Scope scope;
    private final String sourceFile;
    private final long jobExecutionId;
    private final RejectTally tally;
    private final MeterRegistry meters;
    private final List<RejectedRecord> pending = new ArrayList<>();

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
