package dev.nightshift.framework.blueprint;

import org.jspecify.annotations.Nullable;
import org.springframework.batch.infrastructure.item.ExecutionContext;
import org.springframework.batch.infrastructure.item.ItemStreamReader;

/** Remembers that the last item has been read. */
final class ExhaustionReader<T> implements ItemStreamReader<T> {

    private final ItemStreamReader<T> delegate;
    private boolean exhausted;

    ExhaustionReader(ItemStreamReader<T> delegate) {
        this.delegate = delegate;
    }

    /** Whether the reader has reported its end. After an exactly full last chunk, that takes one more read. */
    boolean isExhausted() {
        return exhausted;
    }

    @Override
    public @Nullable T read() throws Exception {
        T item = delegate.read();
        exhausted = item == null;
        return item;
    }

    @Override
    public void open(ExecutionContext executionContext) {
        delegate.open(executionContext);
    }

    @Override
    public void update(ExecutionContext executionContext) {
        delegate.update(executionContext);
    }

    @Override
    public void close() {
        delegate.close();
    }
}
