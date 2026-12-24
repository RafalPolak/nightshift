package dev.nightshift.framework.task;

import dev.nightshift.framework.params.RunContext;

/** A unit of work done in one transaction. It must be safe to run again after a failure. */
@FunctionalInterface
public interface Task {

    /** Does the work and returns how many rows or files were changed. */
    long run(RunContext context) throws Exception;
}
