package dev.nightshift.framework.io;

import dev.nightshift.framework.params.BusinessDate;
import java.util.List;

/** Finds the input files of a business date. */
@FunctionalInterface
public interface FileSource {

    /**
     * Called whenever a step or a partition starts, so it must return the same files for the same state of the inbox.
     * An empty list means that nothing was delivered.
     */
    List<InputFile> find(BusinessDate businessDate);
}
