package dev.nightshift.framework.blueprint;

import java.time.Duration;

/**
 * Limits that apply to every step.
 *
 * @param chunkSize records per transaction
 * @param skipLimit rejected records allowed per input file before its import fails
 * @param maxRetries how often a write is repeated after a temporary database error
 * @param retryDelay pause before each repetition
 * @param fetchSize rows a query loads at a time
 */
public record BatchSettings(int chunkSize, long skipLimit, long maxRetries, Duration retryDelay, int fetchSize) {

    public BatchSettings {
        if (chunkSize < 1 || fetchSize < 1) {
            throw new IllegalArgumentException("chunkSize and fetchSize must be at least 1");
        }
        if (skipLimit < 0 || maxRetries < 0 || retryDelay.isNegative()) {
            throw new IllegalArgumentException("skipLimit, maxRetries and retryDelay must not be negative");
        }
    }

    /** Values that suit files with thousands to millions of records. */
    public static BatchSettings defaults() {
        return new BatchSettings(500, 100, 3, Duration.ofMillis(200), 500);
    }
}
