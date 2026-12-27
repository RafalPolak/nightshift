package dev.nightshift.app.datagen;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** The {@code generate} command of the application. */
public final class SampleDataCommand {

    private static final Logger log = LoggerFactory.getLogger(SampleDataCommand.class);

    private SampleDataCommand() {}

    /** @throws IllegalArgumentException when an option is unknown or makes no sense */
    public static void run(String... args) {
        SampleDataOptions options = SampleDataOptions.parse(args);
        new SampleDataGenerator(options).run();
        log.info(
                "Wrote example data for {} stores and {} days from {} to {}",
                options.stores(),
                options.days(),
                options.firstDay(),
                options.out().toAbsolutePath().normalize());
    }
}
