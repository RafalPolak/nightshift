package dev.nightshift.framework.io;

/** A value together with the input record it was made from, so that a failed write can still name its source. */
public record Sourced<T>(RawRecord source, T value) {}
