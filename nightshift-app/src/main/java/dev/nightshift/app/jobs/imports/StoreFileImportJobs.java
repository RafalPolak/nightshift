package dev.nightshift.app.jobs.imports;

import dev.nightshift.app.domain.InventoryCount;
import dev.nightshift.app.domain.SalesLine;
import dev.nightshift.app.domain.Tender;
import dev.nightshift.app.files.FileType;
import dev.nightshift.app.files.InventoryInput;
import dev.nightshift.app.files.SalesInput;
import dev.nightshift.app.files.TenderInput;
import dev.nightshift.framework.blueprint.BlueprintJobFactory;
import dev.nightshift.framework.blueprint.FileImportStep;
import dev.nightshift.framework.blueprint.JobBlueprint;
import dev.nightshift.framework.blueprint.RecordMapper;
import dev.nightshift.framework.blueprint.TaskStep;
import dev.nightshift.framework.io.TableWrite;
import dev.nightshift.framework.io.TableWrite.Match;
import dev.nightshift.framework.task.SqlTask;
import org.springframework.batch.core.job.Job;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcOperations;

/**
 * Jobs 3 to 5: import what the stores have delivered. The three jobs differ only in the types they handle; each store
 * file is imported on its own and in parallel to the others.
 */
@Configuration(proxyBeanMethods = false)
class StoreFileImportJobs {

    private final BlueprintJobFactory jobs;
    private final RegisteredFiles files;
    private final NamedParameterJdbcOperations jdbc;

    StoreFileImportJobs(BlueprintJobFactory jobs, RegisteredFiles files, NamedParameterJdbcOperations jdbc) {
        this.jobs = jobs;
        this.files = files;
        this.jdbc = jdbc;
    }

    @Bean
    Job salesImportJob(SalesLineMapper mapper) {
        return storeFileImport(
                "salesImportJob",
                "Till transactions of all stores",
                FileType.SALES,
                SalesInput.class,
                mapper,
                TableWrite.insert("staging.sales_line", SalesLine.class));
    }

    @Bean
    Job inventoryImportJob(KnownProducts products) {
        return storeFileImport(
                "inventoryImportJob",
                "Stock counts of all stores",
                FileType.INVENTORY,
                InventoryInput.class,
                (input, context) -> {
                    products.require(input.sku());
                    return new InventoryCount(
                            context.businessDate().value(),
                            context.requireKey(),
                            input.sku(),
                            input.countedQty(),
                            input.receivedQty(),
                            input.adjustmentQty(),
                            input.adjustmentReason());
                },
                TableWrite.insert("staging.inventory_count", InventoryCount.class));
    }

    @Bean
    Job tenderImportJob() {
        return storeFileImport(
                "tenderImportJob",
                "Takings of all stores by register and means of payment",
                FileType.TENDER,
                TenderInput.class,
                (input, context) -> new Tender(
                        context.businessDate().value(),
                        context.requireKey(),
                        input.registerId(),
                        input.tenderType(),
                        input.amount(),
                        input.transactionCount(),
                        input.terminalBatchRef()),
                TableWrite.insert("staging.tender", Tender.class));
    }

    /**
     * What the three jobs have in common. A store without an approved file is left out, and the reconciliations report
     * the gap.
     */
    private <I extends Record, O extends Record> Job storeFileImport(
            String name,
            String description,
            FileType type,
            Class<I> inputType,
            RecordMapper<I, O> mapper,
            TableWrite<O> target) {
        return jobs.create(new JobBlueprint(
                name,
                description,
                FileImportStep.of(
                                "load",
                                inputType,
                                files.of(type),
                                mapper,
                                target.replacing(Match.date("business_date"), Match.key("store_id")))
                        .partitionedBy("storeId")
                        .whenPresent(),
                new TaskStep(
                        "markProcessed",
                        new SqlTask(
                                jdbc,
                                "UPDATE ops.file_registry SET status = 'PROCESSED' WHERE business_date = :businessDate"
                                        + " AND file_type = '" + type + "' AND status = 'VALID'"))));
    }
}
