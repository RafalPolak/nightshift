package dev.nightshift.framework.io;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;
import javax.xml.stream.XMLEventReader;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.events.XMLEvent;
import javax.xml.transform.Source;
import org.jspecify.annotations.Nullable;
import org.springframework.batch.infrastructure.item.ItemStreamReader;
import org.springframework.batch.infrastructure.item.xml.StaxEventItemReader;
import org.springframework.core.io.FileSystemResource;
import org.springframework.oxm.Unmarshaller;
import org.springframework.oxm.UnmarshallingFailureException;
import org.springframework.util.xml.StaxUtils;

/**
 * Repeated elements, read one by one. Spring Batch's reader does not process document types or external entities, so a file
 * cannot make the application read other files (XXE).
 */
record XmlFormat(String element) implements FileFormat {

    @Override
    public ItemStreamReader<RawRecord> reader(Path file, RecordLayout<?> layout) {
        StaxEventItemReader<Map<String, @Nullable String>> reader =
                new StaxEventItemReader<>(new ChildElementsUnmarshaller());
        reader.setResource(new FileSystemResource(file));
        reader.setFragmentRootElementName(element);
        return new PositionedReader<>(
                reader, (position, fields) -> new RawRecord(position, text(fields), () -> fields));
    }

    /** The original text is gone after parsing, so rejects show the fields instead. */
    private static String text(Map<String, @Nullable String> fields) {
        return fields.entrySet().stream().map(Map.Entry::toString).collect(Collectors.joining("; "));
    }

    /** Collects the text of each direct child element of a record. */
    private static final class ChildElementsUnmarshaller implements Unmarshaller {

        @Override
        public boolean supports(Class<?> type) {
            return Map.class.isAssignableFrom(type);
        }

        @Override
        public Object unmarshal(Source source) {
            Map<String, String> fields = new LinkedHashMap<>();
            try {
                XMLEventReader events = StaxUtils.getXMLEventReader(source);
                int depth = 0;
                String name = "";
                while (events.hasNext()) {
                    XMLEvent event = events.nextEvent();
                    if (event.isStartElement()) {
                        depth++;
                        if (depth == 2) {
                            name = event.asStartElement().getName().getLocalPart();
                            fields.put(name, "");
                        }
                    } else if (event.isEndElement()) {
                        depth--;
                    } else if (event.isCharacters() && depth >= 2) {
                        fields.merge(name, event.asCharacters().getData(), String::concat);
                    }
                }
            } catch (XMLStreamException e) {
                throw new UnmarshallingFailureException("The file is not valid XML", e);
            }
            return fields;
        }
    }
}
