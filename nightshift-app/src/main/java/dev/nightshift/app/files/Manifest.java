package dev.nightshift.app.files;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** The MANIFEST file: what a store has sent for a business day. */
public record Manifest(String storeId, LocalDate businessDate, Instant generatedAt, List<Entry> files) {

    /**
     * @param sha256 checksum of the file as 64 lower-case hexadecimal digits
     * @param recordCount number of records, not counting a header line
     */
    public record Entry(FileType type, String name, String sha256, int recordCount) {}
}
