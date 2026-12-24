package dev.nightshift.framework.params;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import org.springframework.batch.core.job.parameters.JobParameters;

/** The trading day a run belongs to. It identifies the job instance, so a day is processed once unless rerun. */
public record BusinessDate(LocalDate value) {

    public static final String PARAMETER = "businessDate";

    public static BusinessDate of(String isoDate) {
        return new BusinessDate(LocalDate.parse(isoDate));
    }

    public static BusinessDate from(JobParameters parameters) {
        LocalDate date = parameters.getLocalDate(PARAMETER);
        if (date == null) {
            throw new IllegalArgumentException("Job parameter '" + PARAMETER + "' is missing");
        }
        return new BusinessDate(date);
    }

    /** The form used in file names, for example {@code 20261217}. */
    public String compact() {
        return DateTimeFormatter.BASIC_ISO_DATE.format(value);
    }

    @Override
    public String toString() {
        return value.toString();
    }
}
