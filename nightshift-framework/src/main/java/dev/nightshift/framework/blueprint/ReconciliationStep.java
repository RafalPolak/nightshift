package dev.nightshift.framework.blueprint;

import dev.nightshift.framework.io.Query;
import dev.nightshift.framework.io.TableWrite;
import dev.nightshift.framework.recon.Reconciler;
import java.util.function.Function;

/**
 * Compares two queries key by key and stores the differences.
 *
 * <p>In the step's counts, <em>read</em> are the keys compared, <em>filtered</em> the ones that match and
 * <em>written</em> the differences.
 *
 * @param <K> key both sides have in common; both queries must return it once and in ascending order
 * @param <L> row of the left side
 * @param <R> row of the right side
 * @param <D> stored difference
 */
public record ReconciliationStep<K extends Comparable<? super K>, L, R, D extends Record>(
        String name, Side<L, K> left, Side<R, K> right, Reconciler<K, L, R, D> reconciler, TableWrite<D> target)
        implements StepBlueprint {

    public ReconciliationStep {
        StepBlueprint.requireValidName(name);
    }

    /** A query and how to get the key from its rows. */
    public record Side<T, K>(Query<T> query, Function<T, K> key) {}
}
