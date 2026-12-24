package dev.nightshift.framework;

import com.zaxxer.hikari.HikariDataSource;
import dev.nightshift.framework.blueprint.BatchPlatform;
import dev.nightshift.framework.blueprint.BatchSettings;
import dev.nightshift.framework.blueprint.BlueprintJobFactory;
import dev.nightshift.framework.blueprint.JobBlueprint;
import dev.nightshift.framework.fault.JdbcRejectSink;
import dev.nightshift.framework.fault.RetryingJobRepository;
import dev.nightshift.framework.params.BusinessDate;
import dev.nightshift.framework.params.RunParameters;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import jakarta.validation.Validation;
import java.time.Duration;
import org.springframework.batch.core.configuration.support.MapJobRegistry;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.parameters.JobParameters;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.batch.core.launch.support.JobOperatorFactoryBean;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.repository.support.JdbcJobRepositoryFactoryBean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** The framework wired to a real PostgreSQL, which all integration tests share. Tables are emptied for every test. */
public final class TestPlatform {

    public static final BusinessDate DAY = BusinessDate.of("2026-12-17");

    private static final HikariDataSource DATA_SOURCE = startDatabase();

    public final JdbcTemplate sql = new JdbcTemplate(DATA_SOURCE);
    public final NamedParameterJdbcTemplate jdbc = new NamedParameterJdbcTemplate(sql);
    public final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    public final BlueprintJobFactory factory;
    public final JobOperator operator;

    public TestPlatform(BatchSettings settings) {
        this(settings, true);
    }

    /** @param protectedRepository whether jobs may be started at the same time */
    public TestPlatform(BatchSettings settings, boolean protectedRepository) {
        JdbcTransactionManager transactionManager = new JdbcTransactionManager(DATA_SOURCE);
        sql.execute("TRUNCATE order_line, reject_record, difference, batch_job_instance CASCADE");
        sql.execute("DROP TRIGGER IF EXISTS fail_once ON order_line");
        JobRepository repository;
        try {
            JdbcJobRepositoryFactoryBean repositoryFactory = new JdbcJobRepositoryFactoryBean();
            repositoryFactory.setDataSource(DATA_SOURCE);
            repositoryFactory.setTransactionManager(transactionManager);
            repositoryFactory.afterPropertiesSet();
            repository = protectedRepository
                    ? RetryingJobRepository.around(repositoryFactory.getObject())
                    : repositoryFactory.getObject();
            JobOperatorFactoryBean operatorFactory = new JobOperatorFactoryBean();
            operatorFactory.setJobRepository(repository);
            operatorFactory.setTransactionManager(transactionManager);
            operatorFactory.setJobRegistry(new MapJobRegistry());
            operatorFactory.afterPropertiesSet();
            operator = operatorFactory.getObject();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        factory = new BlueprintJobFactory(new BatchPlatform(
                repository,
                transactionManager,
                DATA_SOURCE,
                jdbc,
                new SimpleAsyncTaskExecutor("partition-"),
                Validation.buildDefaultValidatorFactory().getValidator(),
                new JdbcRejectSink(jdbc, "reject_record"),
                meters,
                ObservationRegistry.NOOP,
                settings));
    }

    /** Small chunks, so that a handful of records covers several transactions. */
    public static BatchSettings settings(int chunkSize, long skipLimit) {
        return new BatchSettings(chunkSize, skipLimit, 2, Duration.ofMillis(1), 10);
    }

    public Job job(JobBlueprint blueprint) {
        return factory.create(blueprint);
    }

    public JobExecution run(Job job) throws Exception {
        return run(job, RunParameters.forDate(DAY));
    }

    public JobExecution run(Job job, JobParameters parameters) throws Exception {
        return operator.start(job, parameters);
    }

    public int count(String table) {
        return sql.queryForObject("SELECT count(*) FROM " + table, Integer.class);
    }

    private static HikariDataSource startDatabase() {
        PostgreSQLContainer container = new PostgreSQLContainer("postgres:18-alpine");
        container.start();
        HikariDataSource dataSource = new HikariDataSource();
        dataSource.setJdbcUrl(container.getJdbcUrl());
        dataSource.setUsername(container.getUsername());
        dataSource.setPassword(container.getPassword());
        dataSource.setMaximumPoolSize(16);
        new ResourceDatabasePopulator(
                        new ClassPathResource("org/springframework/batch/core/schema-postgresql.sql"),
                        new ClassPathResource("test-schema.sql"))
                .execute(dataSource);
        return dataSource;
    }
}
