package dev.nightshift.app.datagen;

import java.nio.file.Path;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * What the generator creates. The same options always lead to the same files.
 *
 * @param out inbox directory; existing files of the same name are replaced, others are left alone
 * @param linesPerStore approximate number of sales lines per store and day
 * @param defects whether the last day contains the planted defects described in {@link PlantedDefects}
 */
public record SampleDataOptions(
        Path out, LocalDate firstDay, int days, int stores, int linesPerStore, boolean defects, long seed) {

    private static final Set<String> NAMES =
            Set.of("out", "first-day", "days", "stores", "lines-per-store", "defects", "seed");

    public SampleDataOptions {
        if (days < 1 || stores < 1 || stores > 9999 || linesPerStore < 0) {
            throw new IllegalArgumentException(
                    "days must be at least 1, stores between 1 and 9999, lines-per-store 0 or more");
        }
        if (defects && (days < 2 || stores < 6 || linesPerStore < 100)) {
            throw new IllegalArgumentException("Defects need at least 2 days, 6 stores and 100 lines per store;"
                    + " use --defects=false for smaller data");
        }
    }

    /** The options behind the files in {@code sample-data/inbox}. */
    public static SampleDataOptions defaults(Path out) {
        return new SampleDataOptions(out, LocalDate.of(2026, 12, 16), 2, 6, 700, true, 20261216);
    }

    /** Reads options of the form {@code --name=value}. Missing ones keep their default. */
    static SampleDataOptions parse(String... args) {
        Map<String, String> values = new HashMap<>();
        for (String arg : args) {
            String[] parts = arg.split("=", 2);
            String name = parts[0].replaceFirst("^--", "");
            if (parts.length != 2 || !arg.startsWith("--") || !NAMES.contains(name)) {
                throw new IllegalArgumentException("Unknown option '" + arg + "', expected --name=value with one of "
                        + NAMES.stream().sorted().toList());
            }
            values.put(name, parts[1]);
        }
        SampleDataOptions defaults = defaults(Path.of(values.getOrDefault("out", "sample-data/inbox")));
        return new SampleDataOptions(
                defaults.out(),
                LocalDate.parse(
                        values.getOrDefault("first-day", defaults.firstDay().toString())),
                Integer.parseInt(values.getOrDefault("days", String.valueOf(defaults.days()))),
                Integer.parseInt(values.getOrDefault("stores", String.valueOf(defaults.stores()))),
                Integer.parseInt(values.getOrDefault("lines-per-store", String.valueOf(defaults.linesPerStore()))),
                Boolean.parseBoolean(values.getOrDefault("defects", String.valueOf(defaults.defects()))),
                Long.parseLong(values.getOrDefault("seed", String.valueOf(defaults.seed()))));
    }
}
