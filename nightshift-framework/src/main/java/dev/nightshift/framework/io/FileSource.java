package dev.nightshift.framework.io;

import dev.nightshift.framework.params.BusinessDate;
import java.util.List;

/** Finds the input files of a business date. */
@FunctionalInterface
public interface FileSource {

    List<InputFile> find(BusinessDate businessDate);
}
