package dev.nightshift.framework.blueprint;

import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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

    private static final Logger log = LoggerFactory.getLogger(FirstStart.class);

    /** Where the fingerprint is kept in the execution context of the step. Its presence means that the action is done. */
    static final String MARK = "nightshift.input";

    private final String input;
    private final Supplier<String> fingerprint;
    private final Runnable action;
    private String current = "";

    /**
     * @param input what the step reads, for the log
     * @param fingerprint identifies the content of the input, for example by its checksum
     * @param action what has to happen before the first record, for example to remove the rows of an earlier run
     */
    FirstStart(String input, Supplier<String> fingerprint, Runnable action) {
        this.input = input;
        this.fingerprint = fingerprint;
        this.action = action;
    }

    @Override
    public void open(ExecutionContext context) {
        current = fingerprint.get();
        if (!context.containsKey(MARK)) {
            log.debug("Starting {} from the beginning", input);
            action.run();
        } else if (!current.equals(context.getString(MARK))) {
            throw new ItemStreamException("The input has changed since the failed run, so the run cannot be continued. "
                    + "Restore the original file, or process the date again with the 'rerun' parameter.");
        } else {
            log.info("Continuing {} after the last checkpoint", input);
        }
    }

    /** Saves the mark together with the first chunk, and unchanged with every later one. */
    @Override
    public void update(ExecutionContext context) {
        context.putString(MARK, current);
    }
}
