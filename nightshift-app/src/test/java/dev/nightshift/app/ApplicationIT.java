package dev.nightshift.app;

import static org.assertj.core.api.Assertions.assertThat;

import dev.nightshift.app.domain.Store;
import dev.nightshift.app.domain.StoreRepository;
import dev.nightshift.app.files.StoreInput;
import dev.nightshift.framework.blueprint.BlueprintJobFactory;
import dev.nightshift.framework.blueprint.FileImportStep;
import dev.nightshift.framework.blueprint.JobBlueprint;
import dev.nightshift.framework.blueprint.JobConventions;
import dev.nightshift.framework.io.FileFormat;
import dev.nightshift.framework.io.InputFile;
import dev.nightshift.framework.io.TableWrite;
import dev.nightshift.framework.params.BusinessDate;
import dev.nightshift.framework.params.RunParameters;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Runs one job through everything Spring Boot has wired: framework, job repository, schema, metrics. */
@IntegrationTest
class ApplicationIT {

    @Autowired
    private BlueprintJobFactory jobs;

    @Autowired
    private JobConventions conventions;

    @Autowired
    private JobOperator operator;

    @Autowired
    private StoreRepository stores;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private MeterRegistry meters;

    @TempDir
    private Path directory;

    @AfterEach
    void removeStores() {
        jdbc.sql("DELETE FROM central.store").update();
        jdbc.sql("DELETE FROM ops.reject_record").update();
    }

    @Test
    void importsAFileIntoTheMigratedSchema() throws Exception {
        Path file = Files.writeString(directory.resolve("stores.csv"), """
                storeId,name,region,timezone,salesFormat,inventoryFormat,active,openedOn
                0002,Old Town,SOUTH,Europe/Berlin,CSV,XML,true,2012-03-01
                0001,Łódź Centre,NORTH,Europe/Warsaw,FIXED_WIDTH,CSV,true,2011-02-01
                12,Too Short,NORTH,Europe/Berlin,CSV,CSV,true,2011-02-01
                0003,Closed,NORTH,Europe/Berlin,CSV,CSV,false,2011-02-01
                """);
        Job job = jobs.create(new JobBlueprint(
                "smokeTestJob",
                "Imports stores",
                FileImportStep.of(
                        "stores",
                        StoreInput.class,
                        date -> List.of(new InputFile("hq", file, FileFormat.csv())),
                        (input, context) -> new Store(
                                input.storeId(),
                                input.name(),
                                input.region(),
                                input.timezone(),
                                input.salesFormat(),
                                input.inventoryFormat(),
                                input.active(),
                                input.openedOn()),
                        TableWrite.upsert("central.store", Store.class, "store_id"))));

        JobExecution execution = operator.start(job, RunParameters.forDate(BusinessDate.of("2026-12-17")));

        assertThat(execution.getExitStatus().getExitCode()).isEqualTo("COMPLETED_WITH_SKIPS");
        assertThat(stores.findActive()).extracting(Store::storeId).containsExactly("0001", "0002");
        assertThat(stores.findActive().getFirst().name()).isEqualTo("Łódź Centre");
        assertThat(stores.findActive().getFirst().openedOn()).isEqualTo(LocalDate.of(2011, 2, 1));
        assertThat(jdbc.sql("SELECT reason || ': ' || message FROM ops.reject_record")
                        .query(String.class)
                        .single())
                .as("messages are in English although the tests run under a Polish locale")
                .isEqualTo("INVALID_STORE_ID: storeId '12' must match \"\\d{4}\"");
        assertThat(jdbc.sql("SELECT exit_code FROM batch.batch_job_execution WHERE job_execution_id = :id")
                        .param("id", execution.getId())
                        .query(String.class)
                        .single())
                .isEqualTo("COMPLETED_WITH_SKIPS");
        assertThat(meters.find("spring.batch.step").timers())
                .as("steps that are put together late are measured as well")
                .isNotEmpty();
    }

    @Test
    void handWrittenJobsUseTheSameConventionsAsBlueprints() {
        assertThat(conventions).isSameAs(jobs.conventions());
    }
}
