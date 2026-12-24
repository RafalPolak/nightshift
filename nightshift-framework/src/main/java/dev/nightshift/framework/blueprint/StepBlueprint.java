package dev.nightshift.framework.blueprint;

import java.util.regex.Pattern;

/**
 * An immutable description of a step. It says what the step does; {@link BlueprintJobFactory} decides how.
 *
 * @see FileImportStep
 * @see ReconciliationStep
 * @see ExportStep
 * @see TaskStep
 */
public sealed interface StepBlueprint permits FileImportStep, ReconciliationStep, ExportStep, TaskStep {

    /** Name of the step, unique within its job. */
    String name();

    /** Checks a job or step name. Dots and colons are reserved for {@code job.step:partition}. */
    static String requireValidName(String name) {
        if (!Pattern.matches("[a-zA-Z][a-zA-Z0-9]*", name)) {
            throw new IllegalArgumentException("Names consist of letters and digits only: '" + name + "'");
        }
        return name;
    }
}
