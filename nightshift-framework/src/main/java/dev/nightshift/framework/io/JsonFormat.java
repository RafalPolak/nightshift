package dev.nightshift.framework.io;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.batch.infrastructure.item.ItemStreamReader;
import org.springframework.batch.infrastructure.item.ParseException;
import org.springframework.batch.infrastructure.item.json.JsonItemReader;
import org.springframework.batch.infrastructure.item.json.JsonObjectReader;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** An array of objects, read one by one, so the size of the file does not matter. */
record JsonFormat() implements FileFormat {

    @Override
    public ItemStreamReader<RawRecord> reader(Path file, RecordLayout<?> layout) {
        JsonItemReader<ObjectNode> reader = new JsonItemReader<>(new FileSystemResource(file), new ArrayReader());
        return new PositionedReader<>(
                reader, (position, node) -> new RawRecord(position, node.toString(), () -> fields(node)));
    }

    /** Numbers keep the digits they have in the file. Unknown properties are passed on and ignored later. */
    private static Map<String, @Nullable String> fields(ObjectNode node) {
        Map<String, @Nullable String> fields = new HashMap<>();
        for (Map.Entry<String, JsonNode> property : node.properties()) {
            JsonNode value = property.getValue();
            if (value.isContainer()) {
                throw new RejectedRecordException(
                        RecordLayout.reasonFor(property.getKey()), property.getKey() + " must be a single value");
            }
            fields.put(property.getKey(), value.isNull() ? null : value.asString());
        }
        return fields;
    }

    /**
     * Reads the objects of an array one by one.
     *
     * <p>Spring Batch's own reader takes anything that is not an object for the end of the array, so a stray
     * {@code null} would silently cut off the rest of the file. This one accepts only the closing bracket.
     */
    private static final class ArrayReader implements JsonObjectReader<ObjectNode> {

        private static final JsonMapper MAPPER = JsonMapper.builder()
                .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                .disable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .build();

        private @Nullable JsonParser parser;

        /** A restart may continue behind the last record, and then reads once more after the end. */
        private boolean finished;

        @Override
        public void open(Resource resource) throws Exception {
            finished = false;
            parser = MAPPER.createParser(resource.getInputStream());
            if (parser.nextToken() != JsonToken.START_ARRAY) {
                throw new ParseException(resource.getDescription() + " must contain a JSON array");
            }
        }

        @Override
        public @Nullable ObjectNode read() {
            if (finished) {
                return null;
            }
            JsonParser open = Objects.requireNonNull(parser, "Reader must be open before it can be read");
            try {
                JsonToken token = open.nextToken();
                if (token == JsonToken.END_ARRAY) {
                    finished = true;
                    return null;
                }
                if (token != JsonToken.START_OBJECT) {
                    throw new ParseException("Expected a JSON object but found " + token + " at line "
                            + open.currentTokenLocation().getLineNr());
                }
                return MAPPER.readValue(open, ObjectNode.class);
            } catch (JacksonException e) {
                throw new ParseException("The file is not valid JSON", e);
            }
        }

        @Override
        public void close() {
            if (parser != null) {
                parser.close();
            }
        }
    }
}
