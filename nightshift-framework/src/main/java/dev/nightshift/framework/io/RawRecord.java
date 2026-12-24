package dev.nightshift.framework.io;

import java.util.Map;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/**
 * One input record before it is interpreted.
 *
 * <p>Readers never judge the content of a record. The fields are split only when {@link #fields} is asked for them, so
 * a malformed record is rejected with its position and text at hand instead of stopping the reader.
 *
 * @param position line number in text files, record number in JSON and XML files, both starting at 1
 * @param text the record as found in the file; for XML, its fields as {@code name=value} pairs
 * @param fields field values by name; throws {@code RejectedRecordException} when the record is malformed
 */
public record RawRecord(long position, String text, Supplier<Map<String, @Nullable String>> fields) {}
