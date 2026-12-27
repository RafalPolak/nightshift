package dev.nightshift.app.jobs.intake;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** How many of the expected store files can be used. */
record Completeness(int expectedFiles, int validFiles) {

    /** Share of usable files from 0 to 1. Without any expected file there is nothing to process, so it is 0. */
    BigDecimal ratio() {
        return expectedFiles == 0
                ? BigDecimal.ZERO
                : BigDecimal.valueOf(validFiles).divide(BigDecimal.valueOf(expectedFiles), 4, RoundingMode.DOWN);
    }

    /** The counts in words, for logs and reasons. */
    String figures() {
        return validFiles + " of " + expectedFiles + " files are usable";
    }

    /** Whether nothing at all is missing. */
    boolean isComplete() {
        return expectedFiles > 0 && validFiles == expectedFiles;
    }
}
