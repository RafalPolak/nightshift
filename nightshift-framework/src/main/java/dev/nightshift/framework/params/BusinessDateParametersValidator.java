package dev.nightshift.framework.params;

import java.time.LocalDate;
import java.util.Set;
import org.springframework.batch.core.job.parameters.InvalidJobParametersException;
import org.springframework.batch.core.job.parameters.JobParameter;
import org.springframework.batch.core.job.parameters.JobParameters;
import org.springframework.batch.core.job.parameters.JobParametersValidator;

/**
 * Guards the identity of a job instance.
 *
 * <p>Spring Batch derives the identity from name, value <em>and type</em> of every identifying parameter. The same date
 * passed once as text and once as a date, or together with an unknown identifying parameter, would count as a new
 * instance and process the day twice. Both are refused here.
 */
public final class BusinessDateParametersValidator implements JobParametersValidator {

    private static final Set<String> IDENTIFYING = Set.of(BusinessDate.PARAMETER, RunParameters.RERUN);

    @Override
    public void validate(JobParameters parameters) throws InvalidJobParametersException {
        JobParameter<?> date = parameters.getParameter(BusinessDate.PARAMETER);
        if (date == null) {
            throw new InvalidJobParametersException("Job parameter 'businessDate' is required");
        }
        requireIdentifying(date, LocalDate.class);

        JobParameter<?> rerun = parameters.getParameter(RunParameters.RERUN);
        if (rerun != null) {
            requireIdentifying(rerun, Long.class);
            if ((Long) rerun.value() < 1) {
                throw new InvalidJobParametersException("Job parameter 'rerun' must be 1 or higher");
            }
        }

        for (JobParameter<?> parameter : parameters.getIdentifyingParameters()) {
            if (!IDENTIFYING.contains(parameter.name())) {
                throw new InvalidJobParametersException("Job parameter '" + parameter.name()
                        + "' must not be identifying; only businessDate and rerun are");
            }
        }
    }

    /** Checks that a parameter has the right type and counts towards the identity of the run. */
    private static void requireIdentifying(JobParameter<?> parameter, Class<?> type)
            throws InvalidJobParametersException {
        if (!type.isInstance(parameter.value())) {
            throw new InvalidJobParametersException("Job parameter '" + parameter.name() + "' must be a "
                    + type.getName() + " but is a " + parameter.type().getName());
        }
        if (!parameter.identifying()) {
            throw new InvalidJobParametersException("Job parameter '" + parameter.name() + "' must be identifying");
        }
    }
}
