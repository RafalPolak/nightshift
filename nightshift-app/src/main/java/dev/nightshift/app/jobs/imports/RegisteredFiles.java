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
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Finds the store files the intake has approved. Files that nobody has checked are never imported. */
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

    FileSource of(FileType type) {
        return date -> find(type, date);
    }

    private List<InputFile> find(FileType type, BusinessDate date) {
        // Processed files are included, so that an import can be repeated on its own.
        Set<String> approved = new HashSet<>(jdbc.sql("""
                        SELECT file_name FROM ops.file_registry
                        WHERE business_date = :date AND file_type = :type AND status IN ('VALID', 'PROCESSED')""")
                .param("date", date.value())
                .param("type", type.name())
                .query(String.class)
                .list());
        List<InputFile> files = new ArrayList<>();
        for (Store store : stores.findActive()) {
            for (ExpectedFile file : ExpectedFile.of(store, date, inbox)) {
                if (file.type() == type && approved.contains(file.name())) {
                    files.add(new InputFile(store.storeId(), file.path(), file.format()));
                }
            }
        }
        return files;
    }
}
