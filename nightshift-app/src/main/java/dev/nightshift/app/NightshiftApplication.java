package dev.nightshift.app;

import dev.nightshift.app.datagen.SampleDataCommand;
import dev.nightshift.app.ops.JobCommand;
import java.util.Arrays;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/** The entry point for all three uses: server, single job and generator of example data. */
@SpringBootApplication
public class NightshiftApplication {

    /**
     * Without arguments, starts the server with its REST API. {@code run} and {@code restart} run a single job instead,
     * and {@code generate} writes example data without needing a database.
     */
    public static void main(String[] args) throws InterruptedException {
        if (args.length > 0 && args[0].equals("generate")) {
            SampleDataCommand.run(Arrays.copyOfRange(args, 1, args.length));
        } else if (JobCommand.handles(args)) {
            System.exit(JobCommand.execute(NightshiftApplication.class, args));
        } else {
            SpringApplication.run(NightshiftApplication.class, args);
        }
    }
}
