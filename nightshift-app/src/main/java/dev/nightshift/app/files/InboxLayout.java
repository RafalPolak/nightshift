package dev.nightshift.app.files;

import dev.nightshift.framework.params.BusinessDate;
import java.nio.file.Path;

/**
 * Where the files of a business day are and how they are named.
 *
 * <pre>
 * {inbox}/2026-12-17/hq/PRODUCTS_20261217.csv
 * {inbox}/2026-12-17/0001/SALES_0001_20261217.csv
 * </pre>
 */
public record InboxLayout(Path inbox) {

    public Path day(BusinessDate date) {
        return inbox.resolve(date.toString());
    }

    public Path headquartersFile(FileType type, BusinessDate date) {
        return day(date).resolve("hq").resolve(type + "_" + date.compact() + ".csv");
    }

    public Path storeDirectory(String storeId, BusinessDate date) {
        return day(date).resolve(storeId);
    }

    public Path storeFile(FileType type, String storeId, BusinessDate date, String extension) {
        return storeDirectory(storeId, date).resolve(type + "_" + storeId + "_" + date.compact() + "." + extension);
    }
}
