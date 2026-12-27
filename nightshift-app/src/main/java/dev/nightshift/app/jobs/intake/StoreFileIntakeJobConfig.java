package dev.nightshift.app.jobs.intake;

import dev.nightshift.app.config.NightshiftProperties;
import dev.nightshift.app.domain.Store;
import dev.nightshift.app.domain.StoreDayStatus;
import dev.nightshift.app.domain.StoreRepository;
import dev.nightshift.app.files.InboxLayout;
import dev.nightshift.app.files.JsonDocuments;
import dev.nightshift.app.files.OutboxLayout;
import dev.nightshift.framework.blueprint.BlueprintJobFactory;
import dev.nightshift.framework.blueprint.JobConventions;
import dev.nightshift.framework.blueprint.TaskStep;
import dev.nightshift.framework.io.AtomicFiles;
import dev.nightshift.framework.observability.ExitStatuses;
import dev.nightshift.framework.params.BusinessDate;
import dev.nightshift.framework.params.RunContext;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.batch.core.ExitStatus;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.flow.FlowExecutionStatus;
import org.springframework.batch.core.job.flow.JobExecutionDecider;
import org.springframework.batch.core.listener.StepExecutionListener;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.StepExecution;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.infrastructure.item.support.ListItemReader;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * Job 2: checks which stores have delivered, and whether their files are complete and unchanged.
 *
 * <pre>
 * prepare → inspectStores → publishReport → enough usable files? → yes: completed | no: refuseDelivery (fails)
 * </pre>
 *
 * <p>All steps run again on a restart. The usual reason for a restart is that further files have arrived, so earlier
 * findings are of no use.
 */
@Configuration(proxyBeanMethods = false)
class StoreFileIntakeJobConfig {

    static final String JOB = "storeFileIntakeJob";
    private static final String INSUFFICIENT = "INSUFFICIENT";
    private static final Logger log = LoggerFactory.getLogger(StoreFileIntakeJobConfig.class);

    private final StoreRepository stores;
    private final StoreInspector inspector;
    private final IntakeRepository repository;

    StoreFileIntakeJobConfig(StoreRepository stores, StoreInspector inspector, IntakeRepository repository) {
        this.stores = stores;
        this.inspector = inspector;
        this.repository = repository;
    }

    @Bean
    Job storeFileIntakeJob(
            BlueprintJobFactory jobs,
            JobRepository jobRepository,
            PlatformTransactionManager transactionManager,
            InboxLayout inbox,
            OutboxLayout outbox,
            NightshiftProperties properties) {
        JobConventions conventions = jobs.conventions();
        Step prepare = JobConventions.repeatable(jobs.step(JOB, new TaskStep("prepare", this::prepare)));
        Step inspectStores = JobConventions.repeatable(conventions.step(
                JOB,
                "inspectStores",
                (execution, run) -> inspectStores(execution, run, jobRepository, transactionManager)));
        Step publishReport = JobConventions.repeatable(
                jobs.step(JOB, new TaskStep("publishReport", run -> publishReport(run, inbox, outbox))));
        Step refuseDelivery =
                jobs.step(JOB, new TaskStep("refuseDelivery", run -> refuseDelivery(run, properties.intake())));
        JobExecutionDecider decider = new CompletenessDecider(properties.intake());

        return conventions
                .job(JOB, "Checks what the stores have delivered and sets unusable files aside")
                .flow(prepare)
                .on(JobConventions.ANY_COMPLETED)
                .to(inspectStores)
                .on(JobConventions.ANY_COMPLETED)
                .to(publishReport)
                .on(JobConventions.ANY_COMPLETED)
                .to(decider)
                .on(INSUFFICIENT)
                .to(refuseDelivery)
                .from(decider)
                .on("*")
                .end()
                .end()
                .build();
    }

    /** Returns the number of stores that are expected to deliver. */
    private long prepare(RunContext run) {
        List<Store> expected = stores.findActive();
        repository.prepare(run.businessDate(), expected);
        return expected.size();
    }

    /** One store per transaction, so that a problem with one store does not undo the findings about others. */
    private Step inspectStores(
            StepExecution execution,
            RunContext run,
            JobRepository jobRepository,
            PlatformTransactionManager transactionManager) {
        AtomicInteger incomplete = new AtomicInteger();
        return new StepBuilder(execution.getStepName(), jobRepository)
                .<Store, StoreInspection>chunk(1)
                .transactionManager(transactionManager)
                .reader(new ListItemReader<>(stores.findActive()))
                .processor(store -> inspector.inspect(store, run.businessDate()))
                .writer(chunk -> {
                    for (StoreInspection inspection : chunk) {
                        repository.save(run.businessDate(), inspection);
                        if (inspection.status() != StoreDayStatus.VALIDATED) {
                            incomplete.incrementAndGet();
                            log.warn(
                                    "Store {} is {}: {}", inspection.storeId(), inspection.status(), inspection.note());
                        }
                    }
                })
                .listener(new StepExecutionListener() {
                    @Override
                    public @Nullable ExitStatus afterStep(StepExecution finished) {
                        return incomplete.get() > 0 && !finished.getStatus().isUnsuccessful()
                                ? ExitStatuses.COMPLETED_WITH_SKIPS
                                : null;
                    }
                })
                .build();
    }

    /** Also written when the delivery is not sufficient, because that is when people need it most. */
    private long publishReport(RunContext run, InboxLayout inbox, OutboxLayout outbox) throws IOException {
        BusinessDate date = run.businessDate();
        Completeness completeness = repository.completeness(date);
        List<StoreInspection> inspections = repository.findInspections(date);
        List<String> unknown = unknownDirectories(inbox.day(date), inspections);
        if (!unknown.isEmpty()) {
            log.warn("Ignored directories that do not belong to an active store: {}", unknown);
        }
        IntakeReport report = new IntakeReport(
                date.value(),
                completeness.expectedFiles(),
                completeness.validFiles(),
                completeness.ratio(),
                inspections,
                unknown);
        Path file = outbox.file("INTAKE", date, "json");
        AtomicFiles.write(file, JsonDocuments.write(report));
        log.info("Published {}: {}", file, completeness.figures());
        return 1;
    }

    /** Usually a store that headquarters has not announced yet, or a directory with a typing error in its name. */
    private static List<String> unknownDirectories(Path day, List<StoreInspection> inspections) throws IOException {
        if (!Files.isDirectory(day)) {
            return List.of();
        }
        Set<String> known = inspections.stream().map(StoreInspection::storeId).collect(Collectors.toSet());
        known.add("hq");
        try (Stream<Path> children = Files.list(day)) {
            return children.map(child -> child.getFileName().toString())
                    .filter(name -> !known.contains(name))
                    .sorted()
                    .toList();
        }
    }

    /** A step of its own, because a decider can end a job but not say why. */
    private long refuseDelivery(RunContext run, NightshiftProperties.Intake settings) {
        throw new IllegalStateException("The delivery is not sufficient, "
                + repository.completeness(run.businessDate()).figures() + " but "
                + settings.minimumCompleteness()
                        .movePointRight(2)
                        .stripTrailingZeros()
                        .toPlainString()
                + " percent are required. Start the job again when more files have arrived.");
    }

    /** Decides whether there is enough to go on with. The rest of the day then runs without the missing files. */
    private final class CompletenessDecider implements JobExecutionDecider {

        private final NightshiftProperties.Intake settings;

        private CompletenessDecider(NightshiftProperties.Intake settings) {
            this.settings = settings;
        }

        @Override
        public FlowExecutionStatus decide(JobExecution jobExecution, @Nullable StepExecution stepExecution) {
            BusinessDate date = BusinessDate.from(jobExecution.getJobParameters());
            Completeness completeness = repository.completeness(date);
            if (completeness.isComplete()) {
                return new FlowExecutionStatus("COMPLETE");
            }
            if (completeness.ratio().compareTo(settings.minimumCompleteness()) >= 0) {
                log.warn(
                        "The delivery for {} is incomplete, {}. The day is processed without the others.",
                        date,
                        completeness.figures());
                return new FlowExecutionStatus("PARTIAL");
            }
            return new FlowExecutionStatus(INSUFFICIENT);
        }
    }
}
