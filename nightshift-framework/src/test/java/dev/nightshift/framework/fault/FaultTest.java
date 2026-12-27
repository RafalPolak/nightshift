package dev.nightshift.framework.fault;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.nightshift.framework.io.RawRecord;
import dev.nightshift.framework.io.RejectedRecordException;
import dev.nightshift.framework.io.Sourced;
import dev.nightshift.framework.observability.RejectTally;
import dev.nightshift.framework.params.BusinessDate;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.JobInstance;
import org.springframework.batch.core.job.parameters.JobParameters;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.infrastructure.item.Chunk;
import org.springframework.batch.infrastructure.item.ExecutionContext;
import org.springframework.batch.infrastructure.support.transaction.ResourcelessTransactionManager;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.TransientDataAccessResourceException;

/** Rejects, limits and repetitions on their own, without a database. */
class FaultTest {

    private static final RejectSink.Scope SCOPE =
            new RejectSink.Scope(BusinessDate.of("2026-12-17"), "importJob", "load", "a");

    private static final class MemorySink implements RejectSink {

        private final List<RejectedRecord> saved = new ArrayList<>();

        @Override
        public void save(List<RejectedRecord> rejects) {
            saved.addAll(rejects);
        }

        @Override
        public void clear(Scope scope) {
            saved.clear();
        }
    }

    private final MemorySink sink = new MemorySink();
    private final RejectTally tally = new RejectTally();
    private final RejectCollector<String> collector =
            new RejectCollector<>(sink, SCOPE, "a.csv", 42, tally, new SimpleMeterRegistry());

    private static RawRecord raw(long position, String text) {
        return new RawRecord(position, text, Map::of);
    }

    @Test
    void skipsOnlyBadRecordsAndOnlyUpToTheLimit() {
        RejectSkipPolicy policy = new RejectSkipPolicy(2, () -> 0);
        RejectedRecordException bad = new RejectedRecordException("X", "x");

        assertThat(policy.shouldSkip(bad, 1)).isTrue();
        assertThat(policy.shouldSkip(new DuplicateKeyException("x"), -1)).isTrue();
        assertThat(policy.shouldSkip(new IllegalStateException(), 0)).isFalse();
        assertThat(policy.shouldSkip(new TransientDataAccessResourceException("x"), 0))
                .isFalse();
        assertThatThrownBy(() -> policy.shouldSkip(bad, 2))
                .hasMessage("More than 2 records are unusable, the last one because: x")
                .hasNoCause();
        assertThatThrownBy(() -> policy.shouldSkip(
                        new DuplicateKeyException("SQL [INSERT ...]", new SQLException("duplicate\nKey: id=1")), 2))
                .hasMessage("More than 2 records are unusable, the last one because: duplicate; id=1");
    }

    @Test
    void rejectsOfEarlierAttemptsCountTowardsTheLimit() {
        ExecutionContext checkpoint = new ExecutionContext();
        collector.open(checkpoint);
        collector.onSkipInProcess(raw(3, "x"), new RejectedRecordException("X", "x"));
        collector.update(checkpoint);
        collector.onSkipInProcess(raw(4, "y"), new RejectedRecordException("X", "x"));
        collector.update(checkpoint);
        assertThat(collector.rejectedBefore())
                .as("those of this attempt are counted by Spring Batch")
                .isZero();

        RejectCollector<String> restarted =
                new RejectCollector<>(sink, SCOPE, "a.csv", 43, tally, new SimpleMeterRegistry());
        restarted.open(checkpoint);

        assertThat(restarted.rejectedBefore()).isEqualTo(2);
        RejectSkipPolicy policy = new RejectSkipPolicy(3, restarted::rejectedBefore);
        RejectedRecordException bad = new RejectedRecordException("X", "x");
        assertThat(policy.shouldSkip(bad, 0)).isTrue();
        assertThat(policy.shouldSkip(bad, -1)).as("only the kind is asked for").isTrue();
        assertThatThrownBy(() -> policy.shouldSkip(bad, 1)).hasMessageStartingWith("More than 3 records are unusable");
    }

    @Test
    void savesRejectsOnlyTogetherWithTheCheckpoint() {
        collector.onSkipInProcess(raw(3, "x,y"), new RejectedRecordException("BAD_SKU", "No such article"));
        assertThat(sink.saved).isEmpty();

        collector.update(new ExecutionContext());
        collector.update(new ExecutionContext());

        assertThat(sink.saved)
                .containsExactly(new RejectedRecord(
                        SCOPE.businessDate().value(),
                        "importJob",
                        "load",
                        "a",
                        "a.csv",
                        3,
                        "BAD_SKU",
                        "No such article",
                        "x,y",
                        42));
        assertThat(tally.remove(42)).isEqualTo(Map.of("BAD_SKU", 1L));
        assertThat(tally.remove(42)).isEmpty();
    }

    @Test
    void namesTheReasonOfDatabaseErrorsAndKeepsMessagesStorable() {
        Exception cause = new IOException("m\0".repeat(400));
        collector.onSkipInWrite(new Sourced<>(raw(1, "nul \0"), "v"), new DuplicateKeyException("outer", cause));
        collector.onSkipInWrite(new Sourced<>(raw(2, "b"), "v"), new DataIntegrityViolationException("too large"));
        collector.update(new ExecutionContext());

        assertThat(sink.saved)
                .extracting(RejectedRecord::reason)
                .containsExactly("DUPLICATE_RECORD", "CONSTRAINT_VIOLATION");
        assertThat(sink.saved.getFirst().rawText()).isEqualTo("nul \uFFFD");
        assertThat(sink.saved.getFirst().message()).hasSize(500).doesNotContain("\0");
        assertThat(sink.saved.getLast().message()).isEqualTo("too large");
    }

    @Test
    void messagesDoNotDependOnTheLanguageOfTheServer() {
        for (String label : List.of("Detail", "Szczegóły")) {
            Exception cause = new IOException("ERROR: duplicate key value violates unique constraint \"pk\"\n  " + label
                    + ": Key (id)=(1) already exists.\n  Where: somewhere");
            collector.onSkipInWrite(new Sourced<>(raw(1, "a"), "v"), new DuplicateKeyException("outer", cause));
        }
        collector.update(new ExecutionContext());

        assertThat(sink.saved)
                .extracting(RejectedRecord::message)
                .containsOnly(
                        "ERROR: duplicate key value violates unique constraint \"pk\"; Key (id)=(1) already exists.");
    }

    @Test
    void savepointWriterPassesExceptionsOnUnchanged() throws Exception {
        List<String> written = new ArrayList<>();
        ResourcelessTransactionManager transactions = new ResourcelessTransactionManager();
        IOException checked = new IOException("disk");
        IllegalStateException unchecked = new IllegalStateException("bug");

        new SavepointItemWriter<String>(transactions, chunk -> written.addAll(chunk.getItems()))
                .write(Chunk.of("a", "b"));

        assertThat(written).containsExactly("a", "b");
        assertThatThrownBy(() -> new SavepointItemWriter<String>(transactions, chunk -> {
                            throw checked;
                        })
                        .write(Chunk.of("a")))
                .isSameAs(checked);
        assertThatThrownBy(() -> new SavepointItemWriter<String>(transactions, chunk -> {
                            throw unchecked;
                        })
                        .write(Chunk.of("a")))
                .isSameAs(unchecked);
    }

    /** Only what runs in a transaction of its own may be repeated. */
    @Test
    void repeatsWhatPostgresRefusesWhenJobsStartAtTheSameTime() {
        JobRepository repository = mock();
        JobParameters parameters = new JobParameters();
        JobExecution last = new JobExecution(1, new JobInstance(1, "job"), parameters);
        CannotAcquireLockException refused = new CannotAcquireLockException("could not serialize access");
        when(repository.getLastJobExecution("job", parameters))
                .thenThrow(refused, refused)
                .thenReturn(last);
        doThrow(refused).when(repository).update(last);
        JobRepository retrying = RetryingJobRepository.around(repository);

        assertThat(retrying.getLastJobExecution("job", parameters)).isSameAs(last);
        assertThatThrownBy(() -> retrying.update(last)).isSameAs(refused);
        verify(repository, times(1)).update(last);
    }
}
