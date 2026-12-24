package dev.nightshift.framework.fault;

import java.time.LocalDate;

/** One rejected input record, with everything needed to find it again in its source file. */
public record RejectedRecord(
        LocalDate businessDate,
        String jobName,
        String stepName,
        String fileKey,
        String sourceFile,
        long sourcePosition,
        String reason,
        String message,
        String rawText,
        long jobExecutionId) {}
