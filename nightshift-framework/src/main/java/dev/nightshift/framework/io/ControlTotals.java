package dev.nightshift.framework.io;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;

/** Number of lines and named sums of an output file, for its trailer and for checks before it is published. */
public final class ControlTotals<T> {

    private final Map<String, Function<T, BigDecimal>> amounts;
    private final Map<String, BigDecimal> sums = new LinkedHashMap<>();
    private long lineCount;

    /** @param amounts what to add up, by the name of the sum */
    public ControlTotals(Map<String, Function<T, BigDecimal>> amounts) {
        this.amounts = Map.copyOf(amounts);
        amounts.keySet().forEach(name -> sums.put(name, BigDecimal.ZERO));
    }

    /** Counts a line. Called by the writer once per item. */
    void add(T item) {
        lineCount++;
        amounts.forEach((name, amount) -> sums.merge(name, amount.apply(item), BigDecimal::add));
    }

    /** Lines with data, without header, column names and trailer. */
    public long lineCount() {
        return lineCount;
    }

    /** @throws IllegalArgumentException when no such sum was declared, because zero would hide the mistake */
    public BigDecimal sum(String name) {
        BigDecimal sum = sums.get(name);
        if (sum == null) {
            throw new IllegalArgumentException("Unknown total '" + name + "', known are " + sums.keySet());
        }
        return sum;
    }
}
