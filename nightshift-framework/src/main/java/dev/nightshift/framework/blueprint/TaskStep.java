package dev.nightshift.framework.blueprint;

import dev.nightshift.framework.task.Task;

/** Runs one {@link Task} in a transaction. */
public record TaskStep(String name, Task task) implements StepBlueprint {

    public TaskStep {
        StepBlueprint.requireValidName(name);
    }
}
