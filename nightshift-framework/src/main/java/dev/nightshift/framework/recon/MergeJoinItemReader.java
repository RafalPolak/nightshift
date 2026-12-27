package dev.nightshift.framework.recon;

import java.util.Objects;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.springframework.batch.infrastructure.item.ExecutionContext;
import org.springframework.batch.infrastructure.item.ItemStreamReader;
import org.springframework.batch.infrastructure.item.support.AbstractItemCountingItemStreamItemReader;

/**
 * Walks through two sources in key order and pairs up what belongs together (a full outer join). Only one item per side
 * is held in memory.
 *
 * <p>Both sources must deliver each key once and in ascending order as defined by {@link Comparable}; anything else
 * stops the reader. For text keys, PostgreSQL needs {@code ORDER BY ... COLLATE "C"} to sort the way Java does.
 *
 * <p>The checkpoint is the number of pairs. The positions of the two sources would not do, because each source is
 * always read one item ahead. After a restart both are read again and the finished pairs are passed over.
 */
public final class MergeJoinItemReader<K extends Comparable<? super K>, L, R>
        extends AbstractItemCountingItemStreamItemReader<KeyedPair<K, L, R>> {

    private final Side<K, L> left;
    private final Side<K, R> right;

    /**
     * @param leftKey gets the key from an item of the left source
     * @param rightKey gets the key from an item of the right source
     */
    public MergeJoinItemReader(
            ItemStreamReader<L> left, Function<L, K> leftKey, ItemStreamReader<R> right, Function<R, K> rightKey) {
        this.left = new Side<>("left", left, leftKey);
        this.right = new Side<>("right", right, rightKey);
        setName("pairs");
    }

    @Override
    protected void doOpen() throws Exception {
        left.open();
        right.open();
    }

    @Override
    protected @Nullable KeyedPair<K, L, R> doRead() throws Exception {
        K leftKey = left.key;
        K rightKey = right.key;
        if (leftKey == null && rightKey == null) {
            return null;
        }
        if (rightKey == null || (leftKey != null && leftKey.compareTo(rightKey) < 0)) {
            return new KeyedPair<>(Objects.requireNonNull(leftKey), left.take(), null);
        }
        if (leftKey == null || leftKey.compareTo(rightKey) > 0) {
            return new KeyedPair<>(rightKey, null, right.take());
        }
        return new KeyedPair<>(leftKey, left.take(), right.take());
    }

    @Override
    protected void doClose() {
        try {
            left.reader.close();
        } finally {
            right.reader.close();
        }
    }

    /** One source and the item that comes next. */
    private static final class Side<K extends Comparable<? super K>, T> {

        private final String name;
        private final ItemStreamReader<T> reader;
        private final Function<T, K> keyOf;
        private @Nullable T next;
        private @Nullable K key;

        private Side(String name, ItemStreamReader<T> reader, Function<T, K> keyOf) {
            this.name = name;
            this.reader = reader;
            this.keyOf = keyOf;
        }

        /** Reads the first item at once, because the join compares what comes next on both sides. */
        private void open() throws Exception {
            key = null;
            reader.open(new ExecutionContext());
            advance();
        }

        private @Nullable T take() throws Exception {
            T taken = next;
            advance();
            return taken;
        }

        /** Also checks the order. With unsorted input, the join would report differences that do not exist. */
        private void advance() throws Exception {
            K previous = key;
            next = reader.read();
            key = next == null ? null : keyOf.apply(next);
            if (previous != null && key != null && previous.compareTo(key) >= 0) {
                throw new IllegalStateException(
                        "The " + name + " source must be sorted by a unique key, but " + key + " follows " + previous);
            }
        }
    }
}
