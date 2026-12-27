package dev.nightshift.framework.recon;

import java.math.BigDecimal;

/** How far two amounts may be apart and still count as equal. The limit itself is still accepted. */
@FunctionalInterface
public interface Tolerance {

    /** Compares amounts and not their notation, so 1.0 equals 1.00. */
    boolean accepts(BigDecimal expected, BigDecimal actual);

    /** No difference at all. */
    static Tolerance exact() {
        return absolute(BigDecimal.ZERO);
    }

    /** @param limit largest accepted difference, in the unit of the amounts */
    static Tolerance absolute(BigDecimal limit) {
        requireNotNegative(limit);
        return (expected, actual) -> expected.subtract(actual).abs().compareTo(limit) <= 0;
    }

    /** @param percent share of the expected amount, for example 2 for two percent */
    static Tolerance percent(BigDecimal percent) {
        requireNotNegative(percent);
        return (expected, actual) -> {
            BigDecimal limit = expected.abs().multiply(percent).movePointLeft(2);
            return expected.subtract(actual).abs().compareTo(limit) <= 0;
        };
    }

    private static void requireNotNegative(BigDecimal limit) {
        if (limit.signum() < 0) {
            throw new IllegalArgumentException("A tolerance must not be negative: " + limit);
        }
    }
}
