package dev.nightshift.framework.fault;

import dev.nightshift.framework.observability.FailureReasons;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.retry.RetryListener;
import org.springframework.core.retry.RetryPolicy;
import org.springframework.core.retry.RetryState;
import org.springframework.core.retry.Retryable;

/**
 * Leaves a trace of every repetition after a temporary error.
 *
 * <p>A repetition that succeeds shows up nowhere else: the step completes as if nothing had happened. Many of them are the
 * first sign of a database in trouble.
 */
public final class RetryLog implements RetryListener {

    private static final Logger log = LoggerFactory.getLogger(RetryLog.class);

    @Override
    public void beforeRetry(RetryPolicy retryPolicy, Retryable<?> retryable, RetryState retryState) {
        log.warn(
                "Repetition {} after a temporary error: {}",
                retryState.getRetryCount(),
                FailureReasons.of(retryState.getLastException()));
    }
}
