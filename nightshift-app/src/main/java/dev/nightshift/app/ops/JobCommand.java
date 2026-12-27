package dev.nightshift.app.ops;

import dev.nightshift.framework.params.BusinessDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * Runs a single job from the command line and waits for its end.
 *
 * <pre>
 * run endOfDayCloseJob 2026-12-17            start, or continue after a failure
 * run endOfDayCloseJob 2026-12-17 --rerun    process a completed date again
 * restart 57                                 continue a certain execution
 * </pre>
 *
 * <p>Further options, such as {@code --spring.datasource.url=...}, are passed on to Spring.
 */
public final class JobCommand {

    public static final int COMPLETED = 0;
    public static final int FAILED = 1;
    public static final int REFUSED = 2;

    private static final String STARTED_BY = "command line";
    private static final String USAGE = "Usage: run <job> <yyyy-mm-dd> [--rerun] | restart <execution id>";
    private static final Logger log = LoggerFactory.getLogger(JobCommand.class);

    private JobCommand() {}

    /** Whether the arguments ask for a single job instead of the server. */
    public static boolean handles(String... args) {
        return args.length > 0 && (args[0].equals("run") || args[0].equals("restart"));
    }

    /** Returns the exit code of the process. A completed job counts as success, whatever it has found. */
    public static int execute(Class<?> application, String... args) throws InterruptedException {
        List<String> words = new ArrayList<>();
        List<String> options = new ArrayList<>();
        for (String arg : args) {
            (arg.startsWith("--") ? options : words).add(arg);
        }
        boolean rerun = options.remove("--rerun");
        Function<JobRunner, JobExecution> request;
        try {
            request = parse(words, rerun);
        } catch (IllegalArgumentException | DateTimeParseException e) {
            log.error("{}. {}", e.getMessage(), USAGE);
            return REFUSED;
        }

        // Nothing but this job is to run in this process.
        options.add("--nightshift.schedule.end-of-day-cron=-");
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(application)
                .web(WebApplicationType.NONE)
                .run(options.toArray(String[]::new))) {
            JobRunner runner = context.getBean(JobRunner.class);
            JobExecution result = runner.awaitEnd(request.apply(runner));
            return result.getStatus() == BatchStatus.COMPLETED ? COMPLETED : FAILED;
        } catch (JobRefusedException | NotFoundException e) {
            log.error(e.getMessage());
            return REFUSED;
        }
    }

    /** Understands the request before the application starts, so that a typing error is reported at once. */
    private static Function<JobRunner, JobExecution> parse(List<String> words, boolean rerun) {
        if (words.getFirst().equals("run") && words.size() == 3) {
            BusinessDate date = BusinessDate.of(words.get(2));
            return runner -> runner.launch(words.get(1), date, rerun, STARTED_BY);
        }
        if (words.getFirst().equals("restart") && words.size() == 2 && !rerun) {
            long id = Long.parseLong(words.get(1));
            return runner -> runner.relaunch(id, STARTED_BY);
        }
        throw new IllegalArgumentException("Cannot understand '" + String.join(" ", words) + "'");
    }
}
