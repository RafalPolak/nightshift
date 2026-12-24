package dev.nightshift.app;

import dev.nightshift.app.datagen.SampleDataCommand;
import java.util.Arrays;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class NightshiftApplication {

    /** With {@code generate} as first argument, writes example data and ends; this needs no database. */
    public static void main(String[] args) {
        if (args.length > 0 && args[0].equals("generate")) {
            SampleDataCommand.run(Arrays.copyOfRange(args, 1, args.length));
            return;
        }
        SpringApplication.run(NightshiftApplication.class, args);
    }
}
