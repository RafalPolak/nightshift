package dev.nightshift.framework.io;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Converts single field values between text, Java and SQL.
 *
 * <p>The conversion is strict and does not depend on the server's locale. General-purpose converters accept forms such
 * as {@code 0x1F}, {@code 1e5} or {@code 1 000}, which in a sales file point to a defect.
 */
final class FieldValues {

    /** Java itself would also accept a plus sign and the digits of other scripts. */
    private static final Pattern INTEGER = Pattern.compile("-?\\d{1,19}");

    private static final Pattern DECIMAL = Pattern.compile("-?\\d{1,30}(\\.\\d{1,10})?");

    private static final Map<Class<?>, Function<String, Object>> PARSERS = Map.of(
            String.class, text -> text,
            Integer.class, text -> Integer.valueOf(requireInteger(text)),
            Long.class, text -> Long.valueOf(requireInteger(text)),
            Boolean.class, FieldValues::parseBoolean,
            BigDecimal.class, FieldValues::parseDecimal,
            LocalDate.class, LocalDate::parse,
            LocalDateTime.class, LocalDateTime::parse,
            Instant.class, Instant::parse);

    private static final Map<Class<?>, Class<?>> WRAPPERS =
            Map.of(int.class, Integer.class, long.class, Long.class, boolean.class, Boolean.class);

    private FieldValues() {}

    /** Whether a record component of this type can be read, written and stored. */
    static boolean supports(Class<?> type) {
        return type.isEnum() || PARSERS.containsKey(WRAPPERS.getOrDefault(type, type));
    }

    /** Whether values of this type are aligned to the right in files of fixed width. */
    static boolean isNumeric(Class<?> type) {
        return Number.class.isAssignableFrom(WRAPPERS.getOrDefault(type, type));
    }

    /** Parses a non-blank text. Throws a runtime exception when the text is not a value of the type. */
    static Object parse(String text, Class<?> type) {
        if (type.isEnum()) {
            return Arrays.stream(type.getEnumConstants())
                    .filter(constant -> ((Enum<?>) constant).name().equals(text))
                    .findFirst()
                    .orElseThrow(() ->
                            new IllegalArgumentException("not one of " + Arrays.toString(type.getEnumConstants())));
        }
        return PARSERS.get(WRAPPERS.getOrDefault(type, type)).apply(text);
    }

    /** The text of a value as it appears in files. A missing value becomes empty text. */
    static String format(@Nullable Object value) {
        return switch (value) {
            case null -> "";
            case BigDecimal decimal -> decimal.toPlainString();
            case Enum<?> constant -> constant.name();
            default -> value.toString();
        };
    }

    /** Converts to a type every JDBC driver can bind. */
    static @Nullable Object toSql(@Nullable Object value) {
        return switch (value) {
            case null -> null;
            case Enum<?> constant -> constant.name();
            case Instant instant -> instant.atOffset(ZoneOffset.UTC);
            default -> value;
        };
    }

    private static Object parseBoolean(String text) {
        return switch (text) {
            case "true" -> true;
            case "false" -> false;
            default -> throw new IllegalArgumentException("neither true nor false");
        };
    }

    private static String requireInteger(String text) {
        if (!INTEGER.matcher(text).matches()) {
            throw new NumberFormatException("not a whole number");
        }
        return text;
    }

    private static Object parseDecimal(String text) {
        if (!DECIMAL.matcher(text).matches()) {
            throw new NumberFormatException("not a plain decimal number");
        }
        return new BigDecimal(text);
    }
}
