package dev.nightshift.framework.blueprint;

import java.util.Collection;
import java.util.Map;
import java.util.concurrent.ConcurrentSkipListMap;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.builder.SimpleJobBuilder;
import org.springframework.batch.core.step.Step;

/** Builds Spring Batch jobs from blueprints. A new import, reconciliation or export is one call to {@link #create}. */
public final class BlueprintJobFactory {

    private final JobConventions conventions;
    private final StepAssembler steps;
    private final Map<String, JobBlueprint> blueprints = new ConcurrentSkipListMap<>();

    public BlueprintJobFactory(BatchPlatform platform) {
        this.conventions = new JobConventions(platform);
        this.steps = new StepAssembler(platform, conventions);
    }

    public Job create(JobBlueprint blueprint) {
        if (blueprints.putIfAbsent(blueprint.name(), blueprint) != null) {
            throw new IllegalArgumentException("There is already a job named " + blueprint.name());
        }
        SimpleJobBuilder job = conventions
                .job(blueprint.name())
                .start(steps.assemble(blueprint.name(), blueprint.steps().getFirst()));
        blueprint.steps().stream().skip(1).forEach(step -> job.next(steps.assemble(blueprint.name(), step)));
        return job.build();
    }

    /** Builds a single step, for hand-written jobs that use a blueprint among other steps. */
    public Step step(String jobName, StepBlueprint blueprint) {
        return steps.assemble(jobName, blueprint);
    }

    /** All blueprints this factory has built, by name. */
    public Collection<JobBlueprint> blueprints() {
        return blueprints.values();
    }

    /** The conventions of this factory, for jobs that are not built from a blueprint. */
    public JobConventions conventions() {
        return conventions;
    }
}
