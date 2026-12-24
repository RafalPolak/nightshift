package dev.nightshift.framework.recon;

import org.jspecify.annotations.Nullable;

/** What two sources hold for the same key. At least one side is present. */
public record KeyedPair<K, L, R>(
        K key, @Nullable L left, @Nullable R right) {}
