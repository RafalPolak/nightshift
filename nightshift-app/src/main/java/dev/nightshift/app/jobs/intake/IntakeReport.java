package dev.nightshift.app.jobs.intake;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * The result of the intake, published as {@code INTAKE_{date}.json}.
 *
 * @param unknownDirectories directories of the day that do not belong to an active store
 */
record IntakeReport(
        LocalDate businessDate,
        int expectedFiles,
        int validFiles,
        BigDecimal completeness,
        List<StoreInspection> stores,
        List<String> unknownDirectories) {}
