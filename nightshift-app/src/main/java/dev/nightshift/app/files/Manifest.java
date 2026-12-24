package dev.nightshift.app.files;

import java.time.Instant;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/** The MANIFEST file: what a store has sent for a business day. Incomplete or implausible content is refused. */
public record Manifest(String storeId, LocalDate businessDate, Instant generatedAt, List<Entry> files) {

    private static final Set<FileType> STORE_FILES = Set.of(FileType.SALES, FileType.INVENTORY, FileType.TENDER);

    /** Plain names only, so that a manifest cannot point to files outside the store's directory. */
    private static final Pattern FILE_NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_.-]*");

    public Manifest {
        Objects.requireNonNull(storeId, "storeId is missing");
        Objects.requireNonNull(businessDate, "businessDate is missing");
        Objects.requireNonNull(files, "files is missing");
        Set<String> names = new HashSet<>();
        for (Entry file : files) {
            if (!names.add(file.name())) {
                throw new IllegalArgumentException(file.name() + " is announced twice");
            }
        }
    }

    /**
     * @param sha256 checksum of the file as 64 lower-case hexadecimal digits
     * @param recordCount number of records, not counting a header line
     */
    public record Entry(FileType type, String name, String sha256, int recordCount) {

        public Entry {
            if (!STORE_FILES.contains(Objects.requireNonNull(type, "type is missing"))) {
                throw new IllegalArgumentException("Stores do not send a " + type + " file");
            }
            if (!FILE_NAME
                    .matcher(Objects.requireNonNull(name, "name is missing"))
                    .matches()) {
                throw new IllegalArgumentException("Not a plain file name: " + name);
            }
            Objects.requireNonNull(sha256, "sha256 is missing");
            if (recordCount < 0) {
                throw new IllegalArgumentException("recordCount of " + name + " is negative");
            }
        }
    }
}
