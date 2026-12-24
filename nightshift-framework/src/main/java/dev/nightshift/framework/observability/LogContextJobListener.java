package dev.nightshift.framework.observability;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.listener.JobExecutionListener;

/** Opens the {@link LogContext} of a job. Nested jobs get their own context and give the outer one back. */
public final class LogContextJobListener implements JobExecutionListener {

    private final Map<Long, LogContext> open = new ConcurrentHashMap<>();

    @Override
    public void beforeJob(JobExecution execution) {
        open.put(execution.getId(), LogContext.forJob(execution));
    }

    @Override
    public void afterJob(JobExecution execution) {
        LogContext context = open.remove(execution.getId());
        // Missing when the parameters were refused, because the job then ends without having started.
        if (context != null) {
            context.close();
        }
    }
}
