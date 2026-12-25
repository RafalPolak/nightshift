package dev.nightshift.framework.fault;

import dev.nightshift.framework.io.RejectedRecordException;
import org.springframework.batch.core.step.skip.SkipPolicy;
import org.springframework.dao.DataIntegrityViolationException;

/**
 * Skips records that are bad in themselves, up to a limit. Everything else, such as a lost connection or a programming
 * error, fails the step.
 */
public final class RejectSkipPolicy implements SkipPolicy {

    private final long limit;

    public RejectSkipPolicy(long limit) {
        this.limit = limit;
    }

    /** @param skipCount records skipped so far, or a negative number when only the kind of failure is asked for */
    @Override
    public boolean shouldSkip(Throwable failure, long skipCount) {
        if (!(failure instanceof RejectedRecordException || failure instanceof DataIntegrityViolationException)) {
            return false;
        }
        if (skipCount >= limit) {
            throw new IllegalStateException("More than " + limit + " records are unusable, the last one because: "
                    + RejectCollector.messageOf(failure));
        }
        return true;
    }
}
