package dev.nightshift.framework.params;

import org.springframework.batch.core.job.parameters.JobParameters;
import org.springframework.batch.core.job.parameters.JobParametersBuilder;

/**
 * Creates job parameters in the one form the platform accepts.
 *
 * <p>Jobs deliberately have no {@code JobParametersIncrementer}. When a job has one, {@code JobOperator.start} ignores
 * the parameters passed to it, including the business date, and starts the next instance instead.
 */
public final class RunParameters {

    public static final String RERUN = "rerun";

    private RunParameters() {}

    /** Parameters of the first run for a date. Starting them again restarts a failed run or is refused. */
    public static JobParameters forDate(BusinessDate date) {
        return new JobParametersBuilder()
                .addLocalDate(BusinessDate.PARAMETER, date.value())
                .toJobParameters();
    }

    /** Parameters of a deliberate new run for a date that was already processed. */
    public static JobParameters rerun(BusinessDate date, long number) {
        return new JobParametersBuilder(forDate(date)).addLong(RERUN, number).toJobParameters();
    }
}
