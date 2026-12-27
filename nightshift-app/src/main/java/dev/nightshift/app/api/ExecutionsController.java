package dev.nightshift.app.api;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import dev.nightshift.app.ops.ExecutionQueries;
import dev.nightshift.app.ops.ExecutionQueries.Execution;
import dev.nightshift.app.ops.ExecutionQueries.Step;
import dev.nightshift.app.ops.JobRunner;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.time.LocalDate;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Shows runs, continues failed ones and stops running ones. */
@Tag(name = "Executions", description = "What is running or has run")
@RestController
@RequestMapping("/api/v1/executions")
class ExecutionsController {

    /** The fields of the execution and its steps in one flat object. */
    record ExecutionDetails(@JsonUnwrapped Execution execution, List<Step> steps) {}

    private final JobRunner runner;
    private final ExecutionQueries executions;

    ExecutionsController(JobRunner runner, ExecutionQueries executions) {
        this.runner = runner;
        this.executions = executions;
    }

    @Operation(
            summary = "List the latest executions",
            description = "Newest first. The end-of-day job runs others, which are listed as executions of their own.")
    @GetMapping
    List<Execution> list(
            @RequestParam(required = false) @Nullable LocalDate businessDate,
            @RequestParam(required = false) @Nullable String job,
            @RequestParam(defaultValue = "20") @Min(1) @Max(200) int limit) {
        return executions.findLatest(businessDate, job, limit);
    }

    @Operation(summary = "Show an execution with its steps")
    @GetMapping("/{id}")
    ExecutionDetails get(@PathVariable long id) {
        return new ExecutionDetails(executions.get(id), executions.findSteps(id));
    }

    @Operation(
            summary = "Continue an execution that has failed or was stopped",
            description = "Completed steps are skipped, and an import continues after its last committed records.")
    @PostMapping("/{id}/restart")
    ResponseEntity<Execution> restart(@PathVariable long id) {
        return JobsController.accepted(
                executions, runner.relaunch(id, JobsController.STARTED_BY).getId());
    }

    @Operation(
            summary = "Stop a running execution",
            description = "Stops at the next checkpoint, together with everything it has started.")
    @PostMapping("/{id}/stop")
    ResponseEntity<Execution> stop(@PathVariable long id) {
        runner.requestStop(id);
        return JobsController.accepted(executions, id);
    }
}
