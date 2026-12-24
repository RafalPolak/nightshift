package dev.nightshift.app.config;

import dev.nightshift.framework.blueprint.BatchSettings;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Settings of the application.
 *
 * @param dataDirectory where inbox, outbox, quarantine and archive are located
 */
@Validated
@ConfigurationProperties("nightshift")
public record NightshiftProperties(
        @NotNull Path dataDirectory,
        @Valid @DefaultValue Batch batch,
        @Valid @DefaultValue Intake intake,
        @Valid @DefaultValue Reconciliation reconciliation) {

    /**
     * @param cashTolerance how far the cash of a register may be off in EUR
     * @param stockTolerancePercent how far a stock count may be off, in percent of the expected quantity
     */
    public record Reconciliation(
            @DecimalMin("0") @DefaultValue("0.50") BigDecimal cashTolerance,
            @DecimalMin("0") @DefaultValue("2") BigDecimal stockTolerancePercent) {}

    /**
     * @param minimumCompleteness share of the expected store files that must be usable for a day to be processed, from
     *     0 to 1
     */
    public record Intake(
            @DecimalMin("0") @DecimalMax("1") @DefaultValue("0.8")
            BigDecimal minimumCompleteness) {}

    /**
     * @param partitionThreads store files imported at the same time, over all jobs
     * @see BatchSettings
     */
    public record Batch(
            @Min(1) @DefaultValue("500") int chunkSize,
            @Min(0) @DefaultValue("100") long skipLimit,
            @Min(0) @DefaultValue("3") long maxRetries,
            @NotNull @DefaultValue("200ms") Duration retryDelay,
            @Min(1) @DefaultValue("500") int fetchSize,
            @Min(1) @DefaultValue("8") int partitionThreads) {

        BatchSettings toSettings() {
            return new BatchSettings(chunkSize, skipLimit, maxRetries, retryDelay, fetchSize);
        }
    }
}
