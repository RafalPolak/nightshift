package dev.nightshift.framework.blueprint;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** An immutable description of a job whose steps run one after the other. */
public record JobBlueprint(String name, String description, List<StepBlueprint> steps) {

    public JobBlueprint {
        StepBlueprint.requireValidName(name);
        steps = List.copyOf(steps);
        if (steps.isEmpty()) {
            throw new IllegalArgumentException("Job " + name + " has no steps");
        }
        Set<String> names = new HashSet<>();
        for (StepBlueprint step : steps) {
            if (!names.add(step.name())) {
                throw new IllegalArgumentException("Job " + name + " has two steps named " + step.name());
            }
        }
    }

    /** The same with the steps listed one by one. */
    public JobBlueprint(String name, String description, StepBlueprint... steps) {
        this(name, description, List.of(steps));
    }
}
