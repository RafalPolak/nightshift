package dev.nightshift.framework.blueprint;

import dev.nightshift.framework.io.ControlTotals;
import dev.nightshift.framework.io.LineFormat;
import dev.nightshift.framework.io.Query;
import dev.nightshift.framework.params.RunContext;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Writes the result of a query to a file that appears only when it is complete.
 *
 * @param target where the file goes
 * @param header lines before the data
 * @param trailer lines after the data
 * @param amounts what is added up for the trailer and the check, by the name of the sum
 * @param check refuses to publish the file by throwing an exception
 * @param checksum whether a {@code .sha256} file is written next to the target
 */
public record ExportStep<T>(
        String name,
        Query<T> query,
        LineFormat<T> format,
        Function<RunContext, Path> target,
        Function<RunContext, List<String>> header,
        BiFunction<RunContext, ControlTotals<T>, List<String>> trailer,
        Map<String, Function<T, BigDecimal>> amounts,
        Consumer<ControlTotals<T>> check,
        boolean checksum)
        implements StepBlueprint {

    public ExportStep {
        StepBlueprint.requireValidName(name);
    }

    /** Describes a plain file without header, trailer or checks. */
    public static <T> ExportStep<T> of(
            String name, Query<T> query, LineFormat<T> format, Function<RunContext, Path> target) {
        return new ExportStep<>(
                name,
                query,
                format,
                target,
                context -> List.of(),
                (context, totals) -> List.of(),
                Map.of(),
                totals -> {},
                false);
    }

    /** Adds lines at the top, before the names of the columns. */
    public ExportStep<T> withHeader(Function<RunContext, List<String>> newHeader) {
        return new ExportStep<>(name, query, format, target, newHeader, trailer, amounts, check, checksum);
    }

    /** Adds lines at the end, which can use the number of lines and the sums. */
    public ExportStep<T> withTrailer(BiFunction<RunContext, ControlTotals<T>, List<String>> newTrailer) {
        return new ExportStep<>(name, query, format, target, header, newTrailer, amounts, check, checksum);
    }

    /** Adds up an amount under a name, for use in the trailer and the check. */
    public ExportStep<T> summing(String sum, Function<T, BigDecimal> amount) {
        Map<String, Function<T, BigDecimal>> more = new LinkedHashMap<>(amounts);
        more.put(sum, amount);
        return new ExportStep<>(name, query, format, target, header, trailer, more, check, checksum);
    }

    /** Adds a check that runs when all lines are written. If it throws an exception, the file never appears. */
    public ExportStep<T> checkedBy(Consumer<ControlTotals<T>> newCheck) {
        return new ExportStep<>(name, query, format, target, header, trailer, amounts, newCheck, checksum);
    }

    /** Writes a {@code .sha256} file as well, in the form that {@code sha256sum --check} understands. */
    public ExportStep<T> withChecksum() {
        return new ExportStep<>(name, query, format, target, header, trailer, amounts, check, true);
    }
}
