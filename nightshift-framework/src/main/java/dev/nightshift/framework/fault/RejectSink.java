package dev.nightshift.framework.fault;

import dev.nightshift.framework.params.BusinessDate;
import java.util.List;

/** Keeps rejected records. Both methods are called inside the transaction of the import. */
public interface RejectSink {

    /** Saves rejects. Saving the same file position again replaces the earlier entry. */
    void save(List<RejectedRecord> rejects);

    /** Removes the rejects of an earlier run before the same input is imported again. */
    void clear(Scope scope);

    /** The rejects of one import step for one input file. */
    record Scope(BusinessDate businessDate, String jobName, String stepName, String fileKey) {}
}
