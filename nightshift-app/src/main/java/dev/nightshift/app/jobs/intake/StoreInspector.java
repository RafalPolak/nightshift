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
import org.springframework.batch.infrastructure.item.ExecutionContext;
import org.springframework.batch.infrastructure.item.ItemStreamReader;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;

/** Compares what a store has announced in its manifest with what has arrived. */
@Component
class StoreInspector {

    private final InboxLayout inbox;
    private final Quarantine quarantine;
    private final IntakeRepository repository;

    StoreInspector(InboxLayout inbox, Quarantine quarantine, IntakeRepository repository) {
        this.inbox = inbox;
        this.quarantine = quarantine;
        this.repository = repository;
    }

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

    private StoreInspection refuseManifest(String storeId, BusinessDate date, Path manifestFile, String reason) {
        quarantine.add(date, storeId, manifestFile, reason);
        return new StoreInspection(storeId, StoreDayStatus.QUARANTINED, reason, List.of());
    }

    private InspectedFile inspectExpected(Store store, BusinessDate date, ExpectedFile file, Manifest.Entry entry) {
        String sha256 = Checksums.sha256(file.path());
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

    private InspectedFile inspectOther(Store store, BusinessDate date, Path file, Manifest.Entry entry) {
        String sha256 = Checksums.sha256(file);
        return repository
                .findAcceptedSales(store.storeId(), sha256)
                .map(earlier -> inspected(entry, sha256, FileStatus.DUPLICATE, "Same content as " + earlier))
                .orElseGet(() -> refuse(store, date, file, entry, sha256, "The file name is not one of this day"));
    }

    private InspectedFile refuse(
            Store store, BusinessDate date, Path file, Manifest.Entry entry, String sha256, String reason) {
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

    private static String rootMessage(Throwable failure) {
        Throwable root = failure;
        while (root.getCause() != null) {
            root = root.getCause();
        }
        return String.valueOf(root.getMessage());
    }
}
