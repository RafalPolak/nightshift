package dev.nightshift.framework.io;

import java.nio.file.Path;
import org.jspecify.annotations.Nullable;

/**
 * An input file and how to read it.
 *
 * @param key identifies the file's origin, for example a store id; also the partition key
 * @param sha256 checksum of the content that may be imported, or null if any content will do
 */
public record InputFile(
        String key, Path path, FileFormat format, @Nullable String sha256) {

    /** For files that nobody has checked before, such as those from headquarters. */
    public InputFile(String key, Path path, FileFormat format) {
        this(key, path, format, null);
    }

    /**
     * Calculates the checksum of the file as it is now.
     *
     * @throws IllegalStateException when this is not the content that may be imported
     */
    public String checkedSha256() {
        String actual = Checksums.sha256(path);
        if (sha256 != null && !sha256.equals(actual)) {
            throw new IllegalStateException(path.getFileName() + " has changed since it was approved. Process the date"
                    + " again with the 'rerun' parameter, so that the new file is checked as well.");
        }
        return actual;
    }
}
