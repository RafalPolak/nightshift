package dev.nightshift.framework.fault;

import org.springframework.batch.infrastructure.item.Chunk;
import org.springframework.batch.infrastructure.item.ItemWriter;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Makes a failed write repeatable by putting each attempt behind a savepoint.
 *
 * <p>Spring Batch repeats a failed write within the same transaction. PostgreSQL refuses every further statement in a
 * transaction after an error, so without a savepoint the second attempt could never succeed.
 */
public final class SavepointItemWriter<T> implements ItemWriter<T> {

    private final ItemWriter<T> delegate;
    private final TransactionTemplate savepoint;

    public SavepointItemWriter(PlatformTransactionManager transactionManager, ItemWriter<T> delegate) {
        this.delegate = delegate;
        this.savepoint = new TransactionTemplate(transactionManager);
        this.savepoint.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
    }

    @Override
    public void write(Chunk<? extends T> chunk) throws Exception {
        try {
            savepoint.executeWithoutResult(status -> {
                try {
                    delegate.write(chunk);
                } catch (RuntimeException e) {
                    throw e;
                } catch (Exception e) {
                    throw new CheckedFailure(e);
                }
            });
        } catch (CheckedFailure e) {
            throw e.original;
        }
    }

    /** Carries a checked exception through the transaction template, which allows unchecked ones only. */
    private static final class CheckedFailure extends RuntimeException {

        private final Exception original;

        private CheckedFailure(Exception original) {
            super(original);
            this.original = original;
        }
    }
}
