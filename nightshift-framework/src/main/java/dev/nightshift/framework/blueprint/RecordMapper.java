package dev.nightshift.framework.blueprint;

import dev.nightshift.framework.params.RunContext;
import org.jspecify.annotations.Nullable;

/** Turns a validated input record into what is stored. */
@FunctionalInterface
public interface RecordMapper<I, O> {

    /**
     * Returns the mapped record, or null to leave it out on purpose.
     *
     * @throws dev.nightshift.framework.fault.RejectedRecordException when the record cannot be accepted
     */
    @Nullable O map(I input, RunContext context);

    /** Adds another stage, for example a lookup. It is not called for records that were left out. */
    default <N> RecordMapper<I, N> then(RecordMapper<? super O, ? extends N> next) {
        return (input, context) -> {
            O mapped = map(input, context);
            return mapped == null ? null : next.map(mapped, context);
        };
    }
}
