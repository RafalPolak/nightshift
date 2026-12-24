package dev.nightshift.framework.blueprint;

import dev.nightshift.framework.io.FileSource;
import dev.nightshift.framework.io.TableWrite;
import org.jspecify.annotations.Nullable;

/**
 * Reads files, validates and maps their records, and writes them to a table.
 *
 * <p>Input records are checked with Bean Validation. Records that fail are rejected one by one; the import goes on until
 * the skip limit is reached.
 *
 * @param <I> record as it appears in the file
 * @param <O> record as it is stored
 * @param partitionLabel when set, each file is imported in parallel and its key is logged under this name
 * @param optional whether the step may end without doing anything when there is no file
 */
public record FileImportStep<I extends Record, O extends Record>(
        String name,
        Class<I> inputType,
        FileSource source,
        RecordMapper<I, O> mapper,
        TableWrite<O> target,
        @Nullable String partitionLabel,
        boolean optional)
        implements StepBlueprint {

    public FileImportStep {
        StepBlueprint.requireValidName(name);
    }

    /** Describes a step that imports exactly one file, which must exist. */
    public static <I extends Record, O extends Record> FileImportStep<I, O> of(
            String name, Class<I> inputType, FileSource source, RecordMapper<I, O> mapper, TableWrite<O> target) {
        return new FileImportStep<>(name, inputType, source, mapper, target, null, false);
    }

    /** Imports any number of files in parallel, each with its own checkpoint. */
    public FileImportStep<I, O> partitionedBy(String label) {
        return new FileImportStep<>(name, inputType, source, mapper, target, label, optional);
    }

    /** Lets the step end as {@code NOOP} when there is no file. */
    public FileImportStep<I, O> whenPresent() {
        return new FileImportStep<>(name, inputType, source, mapper, target, partitionLabel, true);
    }
}
