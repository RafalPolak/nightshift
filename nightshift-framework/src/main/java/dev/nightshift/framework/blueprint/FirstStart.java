package dev.nightshift.framework.blueprint;

import java.util.function.Supplier;
import org.springframework.batch.infrastructure.item.ExecutionContext;
import org.springframework.batch.infrastructure.item.ItemStream;
import org.springframework.batch.infrastructure.item.ItemStreamException;

/**
 * Runs an action when a step starts from the beginning, but not when it continues after a failure.
 *
 * <p>The mark that the action is done is saved with the first committed chunk. If a run fails earlier, nothing has been
 * written yet and repeating the action does no harm. The mark also holds a fingerprint of the input, because continuing
 * at line 5001 of a file that has been replaced in the meantime would mix two files.
 */
final class FirstStart implements ItemStream {

    static final String MARK = "nightshift.input";

    private final Supplier<String> fingerprint;
    private final Runnable action;
    private String current = "";

    FirstStart(Supplier<String> fingerprint, Runnable action) {
        this.fingerprint = fingerprint;
        this.action = action;
    }

    @Override
    public void open(ExecutionContext context) {
        current = fingerprint.get();
        if (!context.containsKey(MARK)) {
            action.run();
        } else if (!current.equals(context.getString(MARK))) {
            throw new ItemStreamException("The input has changed since the failed run, so the run cannot be continued. "
                    + "Restore the original file, or process the date again with the 'rerun' parameter.");
        }
    }

    @Override
    public void update(ExecutionContext context) {
        context.putString(MARK, current);
    }
}
