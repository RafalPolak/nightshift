package dev.nightshift.app.config;

import com.zaxxer.hikari.HikariDataSource;
import dev.nightshift.framework.blueprint.BatchPlatform;
import dev.nightshift.framework.blueprint.BlueprintJobFactory;
import dev.nightshift.framework.blueprint.JobConventions;
import dev.nightshift.framework.fault.JdbcRejectSink;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import java.time.Clock;
import java.util.Locale;
import org.hibernate.validator.HibernateValidator;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.TaskExecutor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcOperations;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.transaction.PlatformTransactionManager;

/** Connects the batch framework to the services Spring Boot provides. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(NightshiftProperties.class)
class BatchConfiguration {

    /**
     * Connections needed besides one per partition: three imports run side by side, and each has a thread that waits for
     * its partitions and records their progress. One more is left for everything else.
     */
    static final int CONNECTIONS_BESIDE_PARTITIONS = 4;

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    /** Not a default candidate, so that nothing but partitions ends up on these threads. */
    @Bean(defaultCandidate = false)
    ThreadPoolTaskExecutor partitionExecutor(NightshiftProperties properties, HikariDataSource dataSource) {
        int threads = properties.batch().partitionThreads();
        requireEnoughConnections(dataSource.getMaximumPoolSize(), threads);
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(threads);
        executor.setMaxPoolSize(threads);
        executor.setThreadNamePrefix("partition-");
        return executor;
    }

    static void requireEnoughConnections(int poolSize, int partitionThreads) {
        int needed = partitionThreads + CONNECTIONS_BESIDE_PARTITIONS;
        if (poolSize < needed) {
            throw new IllegalStateException("nightshift.batch.partition-threads=" + partitionThreads
                    + " needs spring.datasource.hikari.maximum-pool-size of at least " + needed + " but it is "
                    + poolSize);
        }
    }

    @Bean
    BlueprintJobFactory blueprintJobFactory(
            NightshiftProperties properties,
            JobRepository jobRepository,
            PlatformTransactionManager transactionManager,
            HikariDataSource dataSource,
            NamedParameterJdbcOperations jdbc,
            @Qualifier("partitionExecutor") TaskExecutor partitionExecutor,
            MeterRegistry meters,
            ObservationRegistry observations) {
        return new BlueprintJobFactory(new BatchPlatform(
                jobRepository,
                transactionManager,
                dataSource,
                jdbc,
                partitionExecutor,
                englishValidator(),
                new JdbcRejectSink(jdbc, "ops.reject_record"),
                meters,
                observations,
                properties.batch().toSettings()));
    }

    @Bean
    JobConventions jobConventions(BlueprintJobFactory factory) {
        return factory.conventions();
    }

    /**
     * Validation messages end up in the reject table and in reports. Spring's own validator translates them into the
     * language of the server.
     */
    static Validator englishValidator() {
        return Validation.byProvider(HibernateValidator.class)
                .configure()
                .defaultLocale(Locale.ENGLISH)
                .buildValidatorFactory()
                .getValidator();
    }
}
