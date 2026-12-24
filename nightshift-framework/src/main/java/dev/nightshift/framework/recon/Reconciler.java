package dev.nightshift.framework.recon;

import dev.nightshift.framework.params.RunContext;
import org.jspecify.annotations.Nullable;

/**
 * Decides whether the two sides of a key agree.
 *
 * @param <D> describes a difference; it is what gets stored
 */
@FunctionalInterface
public interface Reconciler<K, L, R, D> {

    /** Returns the difference, or null when both sides agree. */
    @Nullable D reconcile(K key, @Nullable L left, @Nullable R right, RunContext context);
}
