package dev.nightshift.app.jobs.imports;

import dev.nightshift.app.domain.Store;
import dev.nightshift.app.domain.StoreRepository;
import dev.nightshift.app.files.ExpectedFile;
import dev.nightshift.app.files.FileType;
import dev.nightshift.app.files.InboxLayout;
import dev.nightshift.framework.io.FileSource;
import dev.nightshift.framework.io.InputFile;
import dev.nightshift.framework.params.BusinessDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Finds the store files the intake has approved. Files and contents that nobody has checked are never imported. */
@Component
class RegisteredFiles {

    private final JdbcClient jdbc;
    private final StoreRepository stores;
    private final InboxLayout inbox;

    RegisteredFiles(JdbcClient jdbc, StoreRepository stores, InboxLayout inbox) {
        this.jdbc = jdbc;
        this.stores = stores;
        this.inbox = inbox;
    }

    /** The approved files of one type, with the store as key. */
    FileSource of(FileType type) {
        return date -> find(type, date);
    }

    /** Takes the format from the store and the approved checksum from the registry. */
    private List<InputFile> find(FileType type, BusinessDate date) {
        // Processed files are included, so that an import can be repeated on its own.
        Map<String, String> approved = jdbc
                .sql("""
                        SELECT file_name, sha256 FROM ops.file_registry
                        WHERE business_date = :date AND file_type = :type AND status IN ('VALID', 'PROCESSED')""")
                .param("date", date.value())
                .param("type", type.name())
                .query((row, index) -> Map.entry(row.getString("file_name"), row.getString("sha256")))
                .list()
                .stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
        List<InputFile> files = new ArrayList<>();
        for (Store store : stores.findActive()) {
            for (ExpectedFile file : ExpectedFile.of(store, date, inbox)) {
                if (file.type() == type && approved.containsKey(file.name())) {
                    files.add(new InputFile(store.storeId(), file.path(), file.format(), approved.get(file.name())));
                }
            }
        }
        return files;
    }
}
