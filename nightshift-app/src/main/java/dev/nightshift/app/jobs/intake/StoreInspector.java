package dev.nightshift.app.jobs.intake;

import dev.nightshift.app.domain.FileStatus;
import dev.nightshift.app.domain.Store;
import dev.nightshift.app.domain.StoreDayStatus;
import dev.nightshift.app.files.ExpectedFile;
import dev.nightshift.app.files.FileType;
import dev.nightshift.app.files.InboxLayout;
import dev.nightshift.app.files.JsonDocuments;
import dev.nightshift.app.files.Manifest;
import dev.nightshift.app.files.Quarantine;
import dev.nightshift.app.jobs.intake.StoreInspection.InspectedFile;
import dev.nightshift.framework.io.Checksums;
import dev.nightshift.framework.io.RawRecord;
import dev.nightshift.framework.io.RecordLayout;
import dev.nightshift.framework.params.BusinessDate;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.batch.infrastructure.item.ExecutionContext;
import org.springframework.batch.infrastructure.item.ItemStreamReader;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;

/**
 * Compares what a store has announced in its manifest with what has arrived.
 *
 * <p>A file is usable when it has the agreed name, type and checksum, can be read from beginning to end, has as many
 * records as announced, and is not the sales file of another day. Everything else is copied to the quarantine. Only usable
 * files are imported later, and only with exactly the content that was checked here.
 */
@Component
class StoreInspector {

    private static final Logger log = LoggerFactory.getLogger(StoreInspector.class);

    private final InboxLayout inbox;
    private final Quarantine quarantine;
    private final IntakeRepository repository;

    StoreInspector(InboxLayout inbox, Quarantine quarantine, IntakeRepository repository) {
        this.inbox = inbox;
        this.quarantine = quarantine;
        this.repository = repository;
    }

    /** Judges the delivery of one store. Problems with the files are part of the result and never thrown. */
    StoreInspection inspect(Store store, BusinessDate date) {
        String id = store.storeId();
        Path manifestFile = inbox.storeFile(FileType.MANIFEST, id, date, "json");
        if (!Files.isRegularFile(manifestFile)) {
            return new StoreInspection(id, StoreDayStatus.LATE, "There is no manifest", List.of());
        }
        Manifest manifest;
        try {
            manifest = JsonDocuments.read(manifestFile, Manifest.class);
        } catch (JacksonException e) {
            return refuseManifest(id, date, manifestFile, "The manifest cannot be used: " + e.getOriginalMessage());
        }
        if (!manifest.storeId().equals(id) || !manifest.businessDate().equals(date.value())) {
            return refuseManifest(
                    id,
                    date,
                    manifestFile,
                    "The manifest belongs to store " + manifest.storeId() + " on " + manifest.businessDate());
        }

        Map<String, Manifest.Entry> announced = manifest.files().stream()
                .collect(Collectors.toMap(Manifest.Entry::name, entry -> entry, (a, b) -> a, HashMap::new));
        List<InspectedFile> files = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        for (ExpectedFile expected : ExpectedFile.of(store, date, inbox)) {
            Manifest.Entry entry = announced.remove(expected.name());
            if (entry == null || !Files.isRegularFile(expected.path())) {
                missing.add(expected.name() + (entry == null ? " was not announced" : " is missing"));
            } else {
                files.add(inspectExpected(store, date, expected, entry));
            }
        }
        List<InspectedFile> unusable =
                files.stream().filter(file -> file.status() != FileStatus.VALID).toList();
        List<String> notes = new ArrayList<>(missing);
        unusable.forEach(file -> notes.add(file.name() + ": " + file.reason()));
        // Other files do no harm, so they are recorded without an effect on the store's status.
        for (Manifest.Entry entry : announced.values()) {
            Path file = inbox.storeDirectory(id, date).resolve(entry.name());
            if (Files.isRegularFile(file)) {
                files.add(inspectOther(store, date, file, entry));
            }
        }

        StoreDayStatus status = !unusable.isEmpty()
                ? StoreDayStatus.QUARANTINED
                : missing.isEmpty() ? StoreDayStatus.VALIDATED : StoreDayStatus.LATE;
        return new StoreInspection(id, status, notes.isEmpty() ? null : String.join("; ", notes), files);
    }

    /** Without a manifest that can be trusted, nothing can be said about the other files, so none of them is used. */
    private StoreInspection refuseManifest(String storeId, BusinessDate date, Path manifestFile, String problem) {
        String reason = singleLine(problem);
        quarantine.add(date, storeId, manifestFile, reason);
        return new StoreInspection(storeId, StoreDayStatus.QUARANTINED, reason, List.of());
    }

    /** The checks go from cheap to expensive, and the first one that fails names the reason. */
    private InspectedFile inspectExpected(Store store, BusinessDate date, ExpectedFile file, Manifest.Entry entry) {
        String sha256 = Checksums.sha256(file.path());
        if (entry.type() != file.type()) {
            // The imports look files up by their type. This one would count as delivered, but nobody would import it.
            Manifest.Entry corrected =
                    new Manifest.Entry(file.type(), entry.name(), entry.sha256(), entry.recordCount());
            return refuse(
                    store,
                    date,
                    file.path(),
                    corrected,
                    sha256,
                    "The manifest announces this file as " + entry.type() + " and not as " + file.type());
        }
        if (!sha256.equals(entry.sha256())) {
            return refuse(store, date, file.path(), entry, sha256, "The checksum differs from the manifest");
        }
        long records;
        try {
            records = countRecords(file);
        } catch (Exception e) {
            return refuse(store, date, file.path(), entry, sha256, "The file cannot be read: " + rootMessage(e));
        }
        if (records != entry.recordCount()) {
            return refuse(
                    store,
                    date,
                    file.path(),
                    entry,
                    sha256,
                    "The file has " + records + " records but the manifest announces " + entry.recordCount());
        }
        return repository
                .findAcceptedSales(store.storeId(), sha256)
                .map(earlier -> inspected(entry, sha256, FileStatus.DUPLICATE, "Same content as " + earlier))
                .orElseGet(() -> inspected(entry, sha256, FileStatus.VALID, null));
    }

    /** A file nobody expects. Usually it is the sales file of the day before, sent once more. */
    private InspectedFile inspectOther(Store store, BusinessDate date, Path file, Manifest.Entry entry) {
        String sha256 = Checksums.sha256(file);
        return repository
                .findAcceptedSales(store.storeId(), sha256)
                .map(earlier -> {
                    log.info("Ignored {} of store {}: same content as {}", entry.name(), store.storeId(), earlier);
                    return inspected(entry, sha256, FileStatus.DUPLICATE, "Same content as " + earlier);
                })
                .orElseGet(() -> refuse(store, date, file, entry, sha256, "The file name is not one of this day"));
    }

    /** Sets a copy aside. The registry remembers the checksum the file really has, not the announced one. */
    private InspectedFile refuse(
            Store store, BusinessDate date, Path file, Manifest.Entry entry, String sha256, String problem) {
        String reason = singleLine(problem);
        quarantine.add(date, store.storeId(), file, reason);
        return inspected(entry, sha256, FileStatus.QUARANTINED, reason);
    }

    private static InspectedFile inspected(
            Manifest.Entry entry, String sha256, FileStatus status, @Nullable String reason) {
        return new InspectedFile(entry.type(), entry.name(), sha256, entry.recordCount(), status, reason);
    }

    /** Reads the file once in full, which also shows whether its structure is intact. */
    private static long countRecords(ExpectedFile file) throws Exception {
        ItemStreamReader<RawRecord> reader = file.format().reader(file.path(), RecordLayout.of(file.recordType()));
        try {
            reader.open(new ExecutionContext());
            long count = 0;
            for (RawRecord raw = reader.read(); raw != null; raw = reader.read()) {
                if (!raw.text().isBlank()) {
                    count++;
                }
            }
            return count;
        } finally {
            reader.close();
        }
    }

    /**
     * Reasons quote names and values from the files of a store. They end up in the log and in reports, where a line break
     * could pretend to be an entry of its own.
     */
    private static String singleLine(String text) {
        return text.replaceAll("[\\p{Cc}\\u2028\\u2029]+", " ");
    }

    /** The innermost message, since the outer ones only say that reading has failed. */
    private static String rootMessage(Throwable failure) {
        Throwable root = failure;
        while (root.getCause() != null) {
            root = root.getCause();
        }
        return String.valueOf(root.getMessage());
    }
}
