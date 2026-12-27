package dev.nightshift.framework.blueprint;

import dev.nightshift.framework.io.RawRecord;
import dev.nightshift.framework.io.RecordLayout;
import dev.nightshift.framework.io.RejectedRecordException;
import dev.nightshift.framework.io.Sourced;
import dev.nightshift.framework.params.RunContext;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.batch.infrastructure.item.ItemProcessor;

/** Interprets, validates and maps one input record. */
final class ImportProcessor<I extends Record, O> implements ItemProcessor<RawRecord, Sourced<O>> {

    private final RecordLayout<I> layout;
    private final Validator validator;
    private final RecordMapper<I, O> mapper;
    private final RunContext context;

    ImportProcessor(RecordLayout<I> layout, Validator validator, RecordMapper<I, O> mapper, RunContext context) {
        this.layout = layout;
        this.validator = validator;
        this.mapper = mapper;
        this.context = context;
    }

    @Override
    public @Nullable Sourced<O> process(RawRecord raw) {
        if (raw.text().isBlank()) {
            return null;
        }
        I input = layout.read(raw.fields().get());
        validate(input);
        O output = mapper.map(input, context);
        return output == null ? null : new Sourced<>(raw, output);
    }

    /** Reports all violations but uses the first field in alphabetical order as reason, to keep it reproducible. */
    private void validate(I input) {
        List<ConstraintViolation<I>> violations = validator.validate(input).stream()
                .sorted((a, b) -> describe(a).compareTo(describe(b)))
                .toList();
        if (!violations.isEmpty()) {
            throw new RejectedRecordException(
                    RecordLayout.reasonFor(
                            violations.getFirst().getPropertyPath().toString()),
                    String.join(
                            "; ",
                            violations.stream().map(ImportProcessor::describe).toList()));
        }
    }

    /** For example {@code quantity '-2' must be greater than 0}. */
    private static String describe(ConstraintViolation<?> violation) {
        return violation.getPropertyPath() + " '" + violation.getInvalidValue() + "' " + violation.getMessage();
    }
}
