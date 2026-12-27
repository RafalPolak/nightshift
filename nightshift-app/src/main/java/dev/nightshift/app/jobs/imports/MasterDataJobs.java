package dev.nightshift.app.jobs.imports;

import dev.nightshift.app.domain.Product;
import dev.nightshift.app.domain.StockPosition;
import dev.nightshift.app.domain.Store;
import dev.nightshift.app.files.FileType;
import dev.nightshift.app.files.InboxLayout;
import dev.nightshift.app.files.OpeningStockInput;
import dev.nightshift.app.files.ProductInput;
import dev.nightshift.app.files.StoreInput;
import dev.nightshift.framework.blueprint.BlueprintJobFactory;
import dev.nightshift.framework.blueprint.FileImportStep;
import dev.nightshift.framework.blueprint.JobBlueprint;
import dev.nightshift.framework.blueprint.TaskStep;
import dev.nightshift.framework.io.FileFormat;
import dev.nightshift.framework.io.FileSource;
import dev.nightshift.framework.io.InputFile;
import dev.nightshift.framework.io.RejectedRecordException;
import dev.nightshift.framework.io.TableWrite;
import dev.nightshift.framework.io.TableWrite.Match;
import dev.nightshift.framework.params.RunContext;
import dev.nightshift.framework.task.SqlTask;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import java.util.List;
import org.springframework.batch.core.job.Job;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcOperations;

/** Job 1: brings stores, products and the opening stock from headquarters up to date. */
@Configuration(proxyBeanMethods = false)
class MasterDataJobs {

    /**
     * A product that is missing in the catalogue is deactivated. A missing store is not: a store that is no longer
     * expected to deliver would go unnoticed, so headquarters has to mark it as inactive.
     */
    @Bean
    Job masterDataSyncJob(BlueprintJobFactory jobs, InboxLayout inbox, NamedParameterJdbcOperations jdbc) {
        return jobs.create(new JobBlueprint(
                "masterDataSyncJob",
                "Stores, products and opening stock from headquarters",
                FileImportStep.of(
                        "stores",
                        StoreInput.class,
                        headquarters(inbox, FileType.STORES),
                        MasterDataJobs::toStore,
                        TableWrite.upsert("central.store", Store.class, "store_id")
                                .keepingNewer("listed_on")),
                FileImportStep.of(
                        "products",
                        ProductInput.class,
                        headquarters(inbox, FileType.PRODUCTS),
                        MasterDataJobs::toProduct,
                        TableWrite.upsert("central.product", Product.class, "sku")
                                .keepingNewer("listed_on")),
                new TaskStep(
                        "deactivateMissingProducts",
                        new SqlTask(
                                jdbc,
                                "UPDATE central.product SET active = false WHERE active AND listed_on < :businessDate")),
                FileImportStep.of(
                                "openingStock",
                                OpeningStockInput.class,
                                headquarters(inbox, FileType.OPENING_STOCK),
                                MasterDataJobs::toStockPosition,
                                TableWrite.insert("central.stock_position", StockPosition.class)
                                        .replacing(new Match("business_date", MasterDataJobs::dayBefore)))
                        .whenPresent()));
    }

    /** Without a file, the step fails or ends as {@code NOOP}, depending on whether the file is optional. */
    private static FileSource headquarters(InboxLayout inbox, FileType type) {
        return date -> {
            Path file = inbox.headquartersFile(type, date);
            return Files.exists(file) ? List.of(new InputFile("hq", file, FileFormat.csv())) : List.of();
        };
    }

    /** The time zone is checked here, because Bean Validation has no rule for it. */
    private static Store toStore(StoreInput input, RunContext context) {
        if (!ZoneId.getAvailableZoneIds().contains(input.timezone())) {
            throw new RejectedRecordException("INVALID_TIMEZONE", "Unknown time zone " + input.timezone());
        }
        return new Store(
                input.storeId(),
                input.name(),
                input.region(),
                input.timezone(),
                input.salesFormat(),
                input.inventoryFormat(),
                input.active(),
                input.openedOn(),
                context.businessDate().value());
    }

    private static Product toProduct(ProductInput input, RunContext context) {
        return new Product(
                input.sku(),
                input.name(),
                input.category(),
                input.supplierId(),
                input.unitCost(),
                input.retailPrice(),
                input.taxCode(),
                input.reorderPoint(),
                input.active(),
                context.businessDate().value());
    }

    /** The opening stock is what was there before the first day, so it is the closing stock of the day before. */
    private static StockPosition toStockPosition(OpeningStockInput input, RunContext context) {
        return new StockPosition(
                context.businessDate().value().minusDays(1), input.storeId(), input.sku(), input.quantity(), 0);
    }

    private static Object dayBefore(RunContext context) {
        return context.businessDate().value().minusDays(1);
    }
}
