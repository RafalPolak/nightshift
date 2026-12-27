package dev.nightshift.framework.io;

import org.jspecify.annotations.Nullable;
import org.springframework.batch.infrastructure.item.ExecutionContext;
import org.springframework.batch.infrastructure.item.ItemStreamReader;
import org.springframework.batch.infrastructure.item.support.AbstractItemCountingItemStreamItemReader;

/** Turns the items of a counting reader into {@link RawRecord}s that know their position, also after a restart. */
final class PositionedReader<S> implements ItemStreamReader<RawRecord> {

    /** Makes a raw record from an item and its position, which starts at 1. */
    interface Mapping<S> {
        RawRecord map(long position, S item);
    }

    private final AbstractItemCountingItemStreamItemReader<S> delegate;
    private final Mapping<S> mapping;

    PositionedReader(AbstractItemCountingItemStreamItemReader<S> delegate, Mapping<S> mapping) {
        this.delegate = delegate;
        this.mapping = mapping;
        delegate.setName("records");
    }

    @Override
    public @Nullable RawRecord read() throws Exception {
        S item = delegate.read();
        return item == null ? null : mapping.map(delegate.getCurrentItemCount(), item);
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
