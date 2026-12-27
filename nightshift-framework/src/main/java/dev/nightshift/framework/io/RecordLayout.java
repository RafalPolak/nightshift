package dev.nightshift.framework.io;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Derives the layout of files and tables from a record class, so that no field is described twice.
 *
 * <p>A component {@code unitPrice} is the CSV column, JSON property and XML element {@code unitPrice}, and the table
 * column {@code unit_price}.
 */
public final class RecordLayout<T extends Record> {

    private final Class<T> type;
    private final List<Field> fields;
    private final Constructor<T> constructor;

    private RecordLayout(Class<T> type, List<Field> fields, Constructor<T> constructor) {
        this.type = type;
        this.fields = fields;
        this.constructor = constructor;
    }

    /**
     * @throws IllegalArgumentException when a component has a type that cannot be converted, see {@link FieldValues}
     */
    public static <T extends Record> RecordLayout<T> of(Class<T> type) {
        RecordComponent[] components = type.getRecordComponents();
        List<Field> fields = Arrays.stream(components)
                .map(component -> Field.of(type, component))
                .toList();
        Class<?>[] parameterTypes =
                Arrays.stream(components).map(RecordComponent::getType).toArray(Class<?>[]::new);
        try {
            Constructor<T> constructor = type.getDeclaredConstructor(parameterTypes);
            constructor.setAccessible(true);
            return new RecordLayout<>(type, fields, constructor);
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException("Every record has a canonical constructor", e);
        }
    }

    /** Names of the fields in files, in the order of the components. */
    public List<String> names() {
        return fields.stream().map(Field::name).toList();
    }

    /** Names of the columns in tables, in the order of the components. */
    public List<String> columns() {
        return fields.stream().map(Field::column).toList();
    }

    /** Widths of a fixed-width line. Every component must have a {@link Width}. */
    public List<Integer> widths() {
        return fields.stream()
                .map(field -> {
                    if (field.width() < 1) {
                        throw new IllegalArgumentException(
                                "@Width is missing on " + type.getSimpleName() + "." + field.name());
                    }
                    return field.width();
                })
                .toList();
    }

    /** Tells for every component whether it holds a number. */
    List<Boolean> numeric() {
        return fields.stream().map(field -> FieldValues.isNumeric(field.type())).toList();
    }

    /**
     * Creates a record from text values. Blank text counts as a missing value.
     *
     * @throws RejectedRecordException with reason {@code INVALID_<FIELD>} when a value cannot be converted
     */
    public T read(Map<String, @Nullable String> values) {
        List<@Nullable Object> arguments = new ArrayList<>();
        for (Field field : fields) {
            arguments.add(field.read(values.get(field.name())));
        }
        try {
            return constructor.newInstance(arguments.toArray());
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof RejectedRecordException rejected) {
                throw rejected;
            }
            throw new RejectedRecordException("INVALID_RECORD", String.valueOf(e.getCause()));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot create " + type.getName(), e);
        }
    }

    /** Values of a record as text, in component order. */
    public List<String> texts(T record) {
        return fields.stream()
                .map(field -> FieldValues.format(field.get(record)))
                .toList();
    }

    /** Values of a record by table column, ready to be bound to a statement. */
    public Map<String, @Nullable Object> sqlValues(T record) {
        Map<String, @Nullable Object> values = new LinkedHashMap<>();
        fields.forEach(field -> values.put(field.column(), FieldValues.toSql(field.get(record))));
        return values;
    }

    /** Reason code for a problem with one field, for example {@code INVALID_UNIT_PRICE}. */
    public static String reasonFor(String fieldName) {
        return "INVALID_" + snakeCase(fieldName).toUpperCase(Locale.ROOT);
    }

    /** {@code unitPrice} becomes {@code unit_price}. */
    private static String snakeCase(String name) {
        return name.replaceAll("([a-z0-9])([A-Z])", "$1_$2").toLowerCase(Locale.ROOT);
    }

    /**
     * One component. The reflective lookups are done once, because {@link #get} is called for every value of every
     * record.
     */
    private record Field(String name, String column, Class<?> type, int width, Method accessor) {

        static Field of(Class<?> owner, RecordComponent component) {
            if (!FieldValues.supports(component.getType())) {
                throw new IllegalArgumentException("Unsupported type "
                        + component.getType().getName() + " of " + owner.getSimpleName() + "." + component.getName());
            }
            Width width = component.getAnnotation(Width.class);
            Method accessor = component.getAccessor();
            accessor.setAccessible(true);
            return new Field(
                    component.getName(),
                    snakeCase(component.getName()),
                    component.getType(),
                    width == null ? 0 : width.value(),
                    accessor);
        }

        @Nullable Object read(@Nullable String text) {
            if (text == null || text.isBlank()) {
                if (type.isPrimitive()) {
                    throw new RejectedRecordException(reasonFor(name), name + " is missing");
                }
                return null;
            }
            String value = text.strip();
            try {
                return FieldValues.parse(value, type);
            } catch (RuntimeException e) {
                throw new RejectedRecordException(
                        reasonFor(name), name + " '" + value + "' is not valid: " + e.getMessage());
            }
        }

        @Nullable Object get(Record record) {
            try {
                return accessor.invoke(record);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("Cannot read " + name, e);
            }
        }
    }
}
