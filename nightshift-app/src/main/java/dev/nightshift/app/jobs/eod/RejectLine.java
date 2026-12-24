package dev.nightshift.app.jobs.eod;

/** A line of the report about rejected records. */
record RejectLine(
        String sourceFile, long sourcePosition, String reason, String message, String rawText, String jobName) {}
