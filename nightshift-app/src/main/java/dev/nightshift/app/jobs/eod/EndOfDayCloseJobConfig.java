package dev.nightshift.app.jobs.eod;

import dev.nightshift.app.domain.BusinessDayRepository;
import dev.nightshift.app.domain.BusinessDayStatus;
import dev.nightshift.app.files.ArchiveLayout;
import dev.nightshift.app.files.InboxLayout;
import dev.nightshift.app.files.JsonDocuments;
import dev.nightshift.app.files.OutboxLayout;
import dev.nightshift.framework.blueprint.BlueprintJobFactory;
import dev.nightshift.framework.blueprint.ExportStep;
import dev.nightshift.framework.blueprint.JobConventions;
import dev.nightshift.framework.blueprint.StepBlueprint;
import dev.nightshift.framework.blueprint.TaskStep;
import dev.nightshift.framework.io.AtomicFiles;
import dev.nightshift.framework.io.LineFormat;
import dev.nightshift.framework.io.Query;
import dev.nightshift.framework.params.BusinessDate;
import dev.nightshift.framework.params.RunContext;
import dev.nightshift.framework.task.ArchiveTask;
import dev.nightshift.framework.task.RestoreTask;
import java.util.List;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.batch.core.listener.JobExecutionListener;
import org.springframework.batch.core.step.Step;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.SimpleAsyncTaskExecutor;

/**
 * Job 10: runs a whole business day and closes it.
 *
 * <pre>
 * openDay → restoreInbox → masterDataSyncJob → storeFileIntakeJob
 *   → imports:         salesImportJob | inventoryImportJob | tenderImportJob
 *   → reconciliations: salesReconciliationJob | inventoryReconciliationJob
 *   → centralConsolidationJob → financeExportJob
 *   → publishRejects → publishSummary → archiveInbox → cleanUp → closeDay
 * </pre>
 *
 * <p>If one of the jobs fails, the day stays where it is. A restart continues with the job that has failed.
 */
@Configuration(proxyBeanMethods = false)
class EndOfDayCloseJobConfig {

    private static final String JOB = "endOfDayCloseJob";

    private static final String REJECTS = """
            SELECT source_file, source_position, reason, message, raw_text, job_name
            FROM ops.reject_record
            WHERE business_date = :businessDate
            ORDER BY source_file COLLATE "C", source_position""";

    private static final Logger log = LoggerFactory.getLogger(EndOfDayCloseJobConfig.class);

    private final BlueprintJobFactory jobs;
    private final JobOperator childJobOperator;
    private final BusinessDayRepository days;
    private final DaySummaryRepository summaries;
    private final OutboxLayout outbox;

    /** Runs the jobs that work side by side. Their partitions have threads of their own. */
    private final SimpleAsyncTaskExecutor jobThreads = new SimpleAsyncTaskExecutor("job-");

    EndOfDayCloseJobConfig(
            BlueprintJobFactory jobs,
            @Qualifier("childJobOperator") JobOperator childJobOperator,
            BusinessDayRepository days,
            DaySummaryRepository summaries,
            OutboxLayout outbox) {
        this.jobs = jobs;
        this.childJobOperator = childJobOperator;
        this.days = days;
        this.summaries = summaries;
        this.outbox = outbox;
    }

    @Bean
    Job endOfDayCloseJob(
            Job masterDataSyncJob,
            Job storeFileIntakeJob,
            Job salesImportJob,
            Job inventoryImportJob,
            Job tenderImportJob,
            Job salesReconciliationJob,
            Job inventoryReconciliationJob,
            Job centralConsolidationJob,
            Job financeExportJob,
            InboxLayout inbox,
            ArchiveLayout archive,
            Housekeeping housekeeping,
            DayNotifier notifier) {
        JobConventions conventions = jobs.conventions();
        return conventions
                .job(JOB, "Runs all jobs of a business day in order and closes the day")
                .listener(new NotifyingListener(notifier))
                .start(step(new TaskStep("openDay", this::openDay)))
                .next(step(new TaskStep(
                        "restoreInbox",
                        new RestoreTask(
                                run -> archive.file(run.businessDate()), run -> inbox.day(run.businessDate())))))
                .next(child(masterDataSyncJob))
                .next(child(storeFileIntakeJob))
                .next(mark(BusinessDayStatus.INTAKE_DONE, "markIntakeDone"))
                .next(conventions.parallel(
                        JOB,
                        "imports",
                        jobThreads,
                        child(salesImportJob),
                        child(inventoryImportJob),
                        child(tenderImportJob)))
                .next(mark(BusinessDayStatus.IMPORTED, "markImported"))
                .next(conventions.parallel(
                        JOB,
                        "reconciliations",
                        jobThreads,
                        child(salesReconciliationJob),
                        child(inventoryReconciliationJob)))
                .next(mark(BusinessDayStatus.RECONCILED, "markReconciled"))
                .next(child(centralConsolidationJob))
                .next(mark(BusinessDayStatus.POSTED, "markPosted"))
                .next(child(financeExportJob))
                .next(mark(BusinessDayStatus.EXPORTED, "markExported"))
                .next(step(ExportStep.of(
                        "publishRejects",
                        Query.of(REJECTS, RejectLine.class),
                        LineFormat.csv(RejectLine.class),
                        run -> outbox.file("REJECTS", run.businessDate(), "csv"))))
                .next(step(new TaskStep("publishSummary", this::publishSummary)))
                .next(step(new TaskStep(
                        "archiveInbox",
                        new ArchiveTask(
                                run -> inbox.day(run.businessDate()), run -> archive.file(run.businessDate())))))
                .next(step(new TaskStep("cleanUp", housekeeping)))
                .next(step(new TaskStep("closeDay", this::closeDay)))
                .build();
    }

    private Step step(StepBlueprint blueprint) {
        return jobs.step(JOB, blueprint);
    }

    private Step child(Job job) {
        return jobs.conventions().childJob(JOB, job, childJobOperator);
    }

    private Step mark(BusinessDayStatus status, String name) {
        return step(new TaskStep(name, run -> {
            days.moveTo(run.businessDate(), status);
            return 1;
        }));
    }

    private long openDay(RunContext run) {
        BusinessDate date = run.businessDate();
        List<BusinessDate> unclosed = days.findUnclosedBefore(date);
        if (!unclosed.isEmpty()) {
            log.warn("Earlier business days are not closed yet: {}. Stock of {} builds on them.", unclosed, date);
        }
        List<BusinessDate> later = days.findClosedAfter(date);
        if (!later.isEmpty()) {
            log.warn("Later business days are already closed: {}. Repeat them in this order after {}.", later, date);
        }
        days.open(date);
        return 1;
    }

    private long publishSummary(RunContext run) {
        DaySummary summary = summaries.summarize(run.businessDate());
        AtomicFiles.write(outbox.file("EOD_SUMMARY", run.businessDate(), "json"), JsonDocuments.write(summary));
        AtomicFiles.write(outbox.file("EOD_SUMMARY", run.businessDate(), "md"), DaySummaryDocument.render(summary));
        return 2;
    }

    private long closeDay(RunContext run) {
        days.moveTo(run.businessDate(), summaries.summarize(run.businessDate()).result());
        return 1;
    }

    /** Reports the end of the job. A problem with the notification does not change how the day ended. */
    private final class NotifyingListener implements JobExecutionListener {

        private final DayNotifier notifier;

        private NotifyingListener(DayNotifier notifier) {
            this.notifier = notifier;
        }

        @Override
        public void afterJob(JobExecution execution) {
            BusinessDate date = BusinessDate.from(execution.getJobParameters());
            if (execution.getStatus() == BatchStatus.COMPLETED) {
                notifier.dayClosed(summaries.summarize(date));
            } else {
                notifier.dayFailed(date, reasonOf(execution));
            }
        }

        private String reasonOf(JobExecution execution) {
            if (execution.getStatus() == BatchStatus.STOPPED) {
                return "it was stopped";
            }
            String failedSteps = execution.getStepExecutions().stream()
                    .filter(step -> step.getStatus() != BatchStatus.COMPLETED)
                    .map(step -> step.getStepName().substring(JOB.length() + 1))
                    .sorted()
                    .collect(Collectors.joining(", "));
            return "failed in " + failedSteps;
        }
    }
}
