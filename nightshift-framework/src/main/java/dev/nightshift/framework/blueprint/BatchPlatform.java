package dev.nightshift.framework.blueprint;

import dev.nightshift.framework.fault.RejectSink;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import jakarta.validation.Validator;
import javax.sql.DataSource;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.core.task.TaskExecutor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcOperations;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * The services all jobs share.
 *
 * @param transactionManager must manage the same database as the job repository, see ADR-0002
 * @param partitionExecutor runs partitions and nothing else. A step waits here for its partitions, so running steps or
 *     jobs on the same threads could leave none for the partitions they wait for.
 */
public record BatchPlatform(
        JobRepository jobRepository,
        PlatformTransactionManager transactionManager,
        DataSource dataSource,
        NamedParameterJdbcOperations jdbc,
        TaskExecutor partitionExecutor,
        Validator validator,
        RejectSink rejectSink,
        MeterRegistry meters,
        ObservationRegistry observations,
        BatchSettings settings) {}
