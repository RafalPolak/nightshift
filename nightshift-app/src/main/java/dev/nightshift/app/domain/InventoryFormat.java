package dev.nightshift.app.domain;

import dev.nightshift.framework.io.FileFormat;

/** Format in which a store delivers its stock count. */
public enum InventoryFormat {
    CSV("csv", FileFormat.csv()),
    XML("xml", FileFormat.xml("item"));

    private final String extension;
    private final FileFormat fileFormat;

    InventoryFormat(String extension, FileFormat fileFormat) {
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
