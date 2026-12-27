package dev.nightshift.app.config;

import com.zaxxer.hikari.HikariDataSource;
import dev.nightshift.framework.blueprint.BatchPlatform;
import dev.nightshift.framework.blueprint.BlueprintJobFactory;
import dev.nightshift.framework.blueprint.JobConventions;
import dev.nightshift.framework.fault.JdbcRejectSink;
import dev.nightshift.framework.fault.RetryingJobRepository;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import java.time.Clock;
import java.util.Locale;
import org.hibernate.validator.HibernateValidator;
import org.springframework.batch.core.configuration.support.MapJobRegistry;
import org.springframework.batch.core.launch.support.JobOperatorFactoryBean;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.cache.CacheManager;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.SyncTaskExecutor;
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
     * its partitions and records their progress. One more holds the lock that lets only one job run at a time, and one is
     * left for everything else.
     */
    static final int CONNECTIONS_BESIDE_PARTITIONS = 5;

    /** A bean, so that tests can decide what time it is. */
    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    /** Caches in memory without an expiry date. Each user of a cache explains why that is right for its content. */
    @Bean
    CacheManager cacheManager() {
        return new ConcurrentMapCacheManager();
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

    /**
     * With too few connections, partitions would wait for each other until they time out, in the middle of the night.
     * It is better not to start at all.
     */
    static void requireEnoughConnections(int poolSize, int partitionThreads) {
        int needed = partitionThreads + CONNECTIONS_BESIDE_PARTITIONS;
        if (poolSize < needed) {
            throw new IllegalStateException("nightshift.batch.partition-threads=" + partitionThreads
                    + " needs spring.datasource.hikari.maximum-pool-size of at least " + needed + " but it is "
                    + poolSize);
        }
    }

    /** The only factory: all jobs share its conventions, its counters and its connection pool. */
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

    /** The end-of-day job starts several jobs at the same moment. */
    @Bean
    static BeanPostProcessor concurrentJobStarts() {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) {
                return bean instanceof JobRepository repository ? RetryingJobRepository.around(repository) : bean;
            }
        };
    }

    /** Runs the jobs inside the end-of-day job. It must wait for them, however the end-of-day job itself is started. */
    @Bean(defaultCandidate = false)
    JobOperatorFactoryBean childJobOperator(
            JobRepository jobRepository,
            PlatformTransactionManager transactionManager,
            ObservationRegistry observations) {
        JobOperatorFactoryBean operator = new JobOperatorFactoryBean();
        operator.setJobRepository(jobRepository);
        operator.setJobRegistry(new MapJobRegistry());
        operator.setTransactionManager(transactionManager);
        operator.setTaskExecutor(new SyncTaskExecutor());
        operator.setObservationRegistry(observations);
        return operator;
    }

    /** For those who need the names and descriptions of all jobs. */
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
