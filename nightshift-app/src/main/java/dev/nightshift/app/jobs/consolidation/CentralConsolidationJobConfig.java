package dev.nightshift.app.jobs.consolidation;

import dev.nightshift.app.config.NightshiftProperties;
import dev.nightshift.app.domain.StockPosition;
import dev.nightshift.framework.blueprint.BlueprintJobFactory;
import dev.nightshift.framework.blueprint.JobConventions;
import dev.nightshift.framework.blueprint.TaskStep;
import dev.nightshift.framework.io.TableWrite;
import dev.nightshift.framework.io.TableWrite.Match;
import dev.nightshift.framework.params.RunContext;
import dev.nightshift.framework.task.SqlTask;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.sql.DataSource;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.StepExecution;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.infrastructure.item.database.JdbcPagingItemReader;
import org.springframework.batch.infrastructure.item.database.Order;
import org.springframework.batch.infrastructure.item.database.builder.JdbcPagingItemReaderBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcOperations;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * Job 8: posts a reconciled day to the central tables.
 *
 * <pre>
 * guard → postSalesFacts → updateStockPositions → summarizeStores
 * </pre>
 *
 * <p>Every step replaces what an earlier run of the same day has written. The guard runs again on a restart, because data
 * may have been imported in the meantime.
 */
@Configuration(proxyBeanMethods = false)
class CentralConsolidationJobConfig {

    static final String JOB = "centralConsolidationJob";

    /**
     * Adds up the lines of a day by store, article and tax code. Returns are stored as negative quantities and counted
     * as positive ones here.
     */
    private static final String INSERT_SALES_FACTS = """
            INSERT INTO central.daily_sales_fact (business_date, store_id, sku, tax_code, quantity_sold,
                                                  quantity_returned, gross_amount, tax_amount)
            SELECT business_date, store_id, sku, tax_code,
                   coalesce(sum(quantity) FILTER (WHERE txn_type = 'SALE'), 0),
                   coalesce(-sum(quantity) FILTER (WHERE txn_type = 'RETURN'), 0),
                   sum(gross_amount), sum(tax_amount)
            FROM staging.sales_line
            WHERE business_date = :businessDate
            GROUP BY business_date, store_id, sku, tax_code""";

    /** Every article an expected store had, sold or counted. */
    private static final String STOCK_MOVEMENTS = """
            (SELECT store_id, sku,
                    coalesce(p.quantity, 0) AS previous_qty,
                    coalesce(s.quantity, 0) AS sold_qty,
                    c.counted_qty,
                    coalesce(c.received_qty, 0) AS received_qty,
                    coalesce(c.adjustment_qty, 0) AS adjustment_qty,
                    EXISTS (SELECT 1 FROM ops.comparable_store v
                            WHERE v.business_date = d.business_date AND v.store_id = d.store_id) AS comparable
             FROM (SELECT DISTINCT ON (store_id, sku) store_id, sku, quantity
                   FROM central.stock_position
                   WHERE business_date < :businessDate
                   ORDER BY store_id, sku, business_date DESC) p
             FULL JOIN (SELECT store_id, sku, sum(quantity) AS quantity
                        FROM staging.sales_line
                        WHERE business_date = :businessDate
                        GROUP BY store_id, sku) s USING (store_id, sku)
             FULL JOIN (SELECT * FROM staging.inventory_count WHERE business_date = :businessDate) c
                 USING (store_id, sku)
             JOIN ops.store_day_status d USING (store_id)
             WHERE d.business_date = :businessDate) AS movement""";

    /**
     * The figures of every expected store, also of one without sales. The average basket looks at sales only; the
     * return rate is the share of the sold amount that was given back.
     */
    private static final String INSERT_SUMMARIES = """
            INSERT INTO central.store_day_summary (business_date, store_id, gross_amount, tax_amount, transaction_count,
                                                   average_basket, return_rate, shrinkage_value, discrepancy_count)
            SELECT d.business_date, d.store_id,
                   coalesce(s.gross_amount, 0), coalesce(s.tax_amount, 0), coalesce(s.transactions, 0),
                   coalesce(round(s.sold / nullif(s.transactions, 0), 2), 0),
                   coalesce(round(s.returned / nullif(s.sold, 0), 4), 0),
                   coalesce(r.shrinkage_value, 0), coalesce(r.discrepancies, 0)
            FROM ops.store_day_status d
            LEFT JOIN (SELECT store_id,
                              sum(gross_amount) AS gross_amount,
                              sum(tax_amount) AS tax_amount,
                              count(DISTINCT txn_id) FILTER (WHERE txn_type = 'SALE') AS transactions,
                              coalesce(sum(gross_amount) FILTER (WHERE txn_type = 'SALE'), 0) AS sold,
                              coalesce(-sum(gross_amount) FILTER (WHERE txn_type = 'RETURN'), 0) AS returned
                       FROM staging.sales_line
                       WHERE business_date = :businessDate
                       GROUP BY store_id) s USING (store_id)
            LEFT JOIN (SELECT store_id,
                              count(*) AS discrepancies,
                              -sum(value_at_cost) FILTER (WHERE discrepancy_type = 'SHRINKAGE') AS shrinkage_value
                       FROM central.recon_discrepancy
                       WHERE business_date = :businessDate
                       GROUP BY store_id) r USING (store_id)
            WHERE d.business_date = :businessDate""";

    private static final TableWrite<StockPosition> POSITIONS =
            TableWrite.insert("central.stock_position", StockPosition.class).replacing(Match.date("business_date"));

    private final BlueprintJobFactory jobs;
    private final JobRepository jobRepository;
    private final PlatformTransactionManager transactionManager;
    private final DataSource dataSource;
    private final NamedParameterJdbcOperations jdbc;
    private final int chunkSize;

    CentralConsolidationJobConfig(
            BlueprintJobFactory jobs,
            JobRepository jobRepository,
            PlatformTransactionManager transactionManager,
            DataSource dataSource,
            NamedParameterJdbcOperations jdbc,
            NightshiftProperties properties) {
        this.jobs = jobs;
        this.jobRepository = jobRepository;
        this.transactionManager = transactionManager;
        this.dataSource = dataSource;
        this.jdbc = jdbc;
        this.chunkSize = properties.batch().chunkSize();
    }

    @Bean
    Job centralConsolidationJob(ConsolidationGuard guard) {
        JobConventions conventions = jobs.conventions();
        return conventions
                .job(JOB, "Posts the reconciled day to the central tables")
                .start(JobConventions.repeatable(jobs.step(JOB, new TaskStep("guard", guard))))
                .next(jobs.step(
                        JOB,
                        new TaskStep(
                                "postSalesFacts",
                                new SqlTask(
                                        jdbc,
                                        "DELETE FROM central.daily_sales_fact WHERE business_date = :businessDate",
                                        INSERT_SALES_FACTS))))
                .next(conventions.step(JOB, "updateStockPositions", this::updateStockPositions))
                .next(jobs.step(
                        JOB,
                        new TaskStep(
                                "summarizeStores",
                                new SqlTask(
                                        jdbc,
                                        "DELETE FROM central.store_day_summary WHERE business_date = :businessDate",
                                        INSERT_SUMMARIES))))
                .build();
    }

    /** Written by hand because it reads pages from the database, which no blueprint does. */
    private Step updateStockPositions(StepExecution execution, RunContext run) {
        return new StepBuilder(execution.getStepName(), jobRepository)
                .<StockMovement, StockPosition>chunk(chunkSize).transactionManager(transactionManager).stream(
                                jobs.conventions().onFirstStart("stock movements", () -> POSITIONS.clear(jdbc, run)))
                        .reader(stockMovements(run))
                        .processor(movement -> movement.close(run.businessDate()))
                        .writer(chunk -> POSITIONS.write(jdbc, chunk.getItems()))
                        .build();
    }

    /** Reads page by page in key order, so that a restart continues after the last key that was committed. */
    private JdbcPagingItemReader<StockMovement> stockMovements(RunContext run) {
        Map<String, Order> sortKeys = new LinkedHashMap<>();
        sortKeys.put("store_id", Order.ASCENDING);
        sortKeys.put("sku", Order.ASCENDING);
        try {
            return new JdbcPagingItemReaderBuilder<StockMovement>()
                    .name("stockMovements")
                    .dataSource(dataSource)
                    .selectClause("*")
                    .fromClause(STOCK_MOVEMENTS)
                    .sortKeys(sortKeys)
                    .parameterValues(Map.of("businessDate", run.businessDate().value()))
                    .rowMapper(new DataClassRowMapper<>(StockMovement.class))
                    .pageSize(chunkSize)
                    .build();
        } catch (Exception e) {
            throw new IllegalStateException("Cannot create the reader for stock movements", e);
        }
    }
}
