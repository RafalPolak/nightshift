package dev.nightshift.framework.fault;

import java.time.Duration;
import java.util.List;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.resilience.retry.MethodRetrySpec;
import org.springframework.resilience.retry.SimpleRetryInterceptor;

/**
 * Lets jobs start at the same time.
 *
 * <p>Spring Batch creates job and step executions in serializable transactions, which protects against starting the same
 * job twice. It also looks for the last execution in this way. When different jobs do this at the same moment, PostgreSQL
 * refuses some of them although they do not disturb each other, and expects the client to try again. All these methods
 * run in a transaction of their own, so a refused one has left nothing behind and can be repeated.
 */
public final class RetryingJobRepository {

    private static final long MAX_RETRIES = 20;

    /** The number of repetitions is limit enough. */
    private static final Duration NO_TIMEOUT = Duration.ZERO;

    private static final Duration DELAY = Duration.ofMillis(10);
    private static final Duration MAX_DELAY = Duration.ofMillis(200);

    private RetryingJobRepository() {}

    /**
     * Returns a repository that repeats refused calls for a while, with growing pauses. All other calls go straight
     * through.
     */
    public static JobRepository around(JobRepository repository) {
        MethodRetrySpec serializable = new MethodRetrySpec(
                List.of(TransientDataAccessException.class),
                List.of(),
                (method, failure) -> method.getName().startsWith("create")
                        || method.getName().equals("getLastJobExecution"),
                MAX_RETRIES,
                NO_TIMEOUT,
                DELAY,
                DELAY,
                1.5,
                MAX_DELAY);
        ProxyFactory proxy = new ProxyFactory(JobRepository.class, new SimpleRetryInterceptor(serializable));
        proxy.setTarget(repository);
        return (JobRepository) proxy.getProxy(JobRepository.class.getClassLoader());
    }
}
