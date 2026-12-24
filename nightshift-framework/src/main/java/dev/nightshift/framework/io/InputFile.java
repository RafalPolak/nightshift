package dev.nightshift.framework.io;

import java.nio.file.Path;

/**
 * An input file and how to read it.
 *
 * @param key identifies the file's origin, for example a store id; also the partition key
 */
public record InputFile(String key, Path path, FileFormat format) {}
