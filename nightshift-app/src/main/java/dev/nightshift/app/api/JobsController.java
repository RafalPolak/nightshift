package dev.nightshift.app.api;

import dev.nightshift.app.ops.ExecutionQueries;
import dev.nightshift.app.ops.ExecutionQueries.Execution;
import dev.nightshift.app.ops.JobRunner;
import dev.nightshift.framework.params.BusinessDate;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.net.URI;
import java.time.LocalDate;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Lists the jobs and starts them in the background. */
@Tag(name = "Jobs", description = "What can be run")
@RestController
@RequestMapping("/api/v1/jobs")
class JobsController {

    static final String STARTED_BY = "api";

    /** A job that can be started. */
    record JobInfo(String name, String description) {}

    /** @param rerun whether to process a date again that was already completed; may be left out */
    record StartRequest(
            @NotNull LocalDate businessDate, @Nullable Boolean rerun) {}

    private final JobRunner runner;
    private final ExecutionQueries executions;

    JobsController(JobRunner runner, ExecutionQueries executions) {
        this.runner = runner;
        this.executions = executions;
    }

    @Operation(summary = "List all jobs")
    @GetMapping
    List<JobInfo> list() {
        return runner.descriptions().entrySet().stream()
                .map(job -> new JobInfo(job.getKey(), job.getValue()))
                .toList();
    }

    @Operation(
            summary = "Start a job",
            description = "Starts the job for a business date in the background, or continues the last run if it has"
                    + " failed. A completed date is processed again only with rerun=true. Only one job runs at a time.")
    @PostMapping("/{name}/executions")
    ResponseEntity<Execution> start(@PathVariable String name, @Valid @RequestBody StartRequest request) {
        JobExecution started = runner.launch(
                name, new BusinessDate(request.businessDate()), Boolean.TRUE.equals(request.rerun()), STARTED_BY);
        return accepted(executions, started.getId());
    }

    /** 202 with the address at which the progress can be followed. The job has only just begun. */
    static ResponseEntity<Execution> accepted(ExecutionQueries executions, long id) {
        return ResponseEntity.accepted()
                .location(URI.create("/api/v1/executions/" + id))
                .body(executions.get(id));
    }
}
