package dev.nightshift.framework.fault;

import dev.nightshift.framework.io.RejectedRecordException;
import java.util.function.LongSupplier;
import org.springframework.batch.core.step.skip.SkipPolicy;
import org.springframework.dao.DataIntegrityViolationException;

/**
 * Skips records that are bad in themselves, up to a limit. Everything else, such as a lost connection or a programming
 * error, fails the step.
 *
 * <p>The limit applies to a file and not to an attempt to import it. Spring Batch counts from zero again when a step is
 * restarted, so with its count alone, every restart would let another portion of a broken file in.
 */
public final class RejectSkipPolicy implements SkipPolicy {

    private final long limit;
    private final LongSupplier rejectedBefore;

    /**
     * @param limit rejected records allowed per file
     * @param rejectedBefore how many records of the file were rejected by the attempts that this one continues
     */
    public RejectSkipPolicy(long limit, LongSupplier rejectedBefore) {
        this.limit = limit;
        this.rejectedBefore = rejectedBefore;
    }

    /**
     * @param skipCount records skipped by this attempt so far, or a negative number when only the kind of failure is
     *     asked for
     * @throws IllegalStateException when the limit is reached; its message ends up as the reason of the failed step
     */
    @Override
    public boolean shouldSkip(Throwable failure, long skipCount) {
        if (!(failure instanceof RejectedRecordException || failure instanceof DataIntegrityViolationException)) {
            return false;
        }
        if (skipCount >= 0 && rejectedBefore.getAsLong() + skipCount >= limit) {
            throw new IllegalStateException("More than " + limit + " records are unusable, the last one because: "
                    + RejectCollector.messageOf(failure));
        }
        return true;
    }
}
