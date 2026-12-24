package dev.nightshift.app.domain;

import dev.nightshift.framework.io.FileFormat;

/** Format in which a store delivers its sales. Stores with old tills send lines of fixed width. */
public enum SalesFormat {
    CSV("csv", FileFormat.csv()),
    FIXED_WIDTH("dat", FileFormat.fixedWidth());

    private final String extension;
    private final FileFormat fileFormat;

    SalesFormat(String extension, FileFormat fileFormat) {
        this.extension = extension;
        this.fileFormat = fileFormat;
    }

    public String extension() {
        return extension;
    }

    public FileFormat fileFormat() {
        return fileFormat;
    }
}
