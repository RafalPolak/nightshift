package dev.nightshift.framework.observability;

/** How steps are named: {@code <job>.<step>}, and {@code <job>.<step>:<key>} for the partitions of a step. */
final class StepNames {

    static final String PARTITION_SEPARATOR = ":";

    private StepNames() {}
}
