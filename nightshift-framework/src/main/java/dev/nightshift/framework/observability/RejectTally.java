package dev.nightshift.framework.observability;

import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/** Counts rejects by reason while a job runs, across all of its partitions, for the job's summary line. */
public final class RejectTally {

    private final Map<Long, Map<String, Long>> countsByJobExecution = new ConcurrentHashMap<>();

    /** Called by partitions at the same time. */
    public void add(long jobExecutionId, String reason) {
        countsByJobExecution
                .computeIfAbsent(jobExecutionId, id -> new ConcurrentHashMap<>())
                .merge(reason, 1L, Long::sum);
    }

    /** Returns the counts of a finished job and forgets them. */
    public SortedMap<String, Long> remove(long jobExecutionId) {
        Map<String, Long> counts = countsByJobExecution.remove(jobExecutionId);
        return counts == null ? new TreeMap<>() : new TreeMap<>(counts);
    }
}
