package dev.nightshift.app.config;

import dev.nightshift.app.files.ArchiveLayout;
import dev.nightshift.app.files.InboxLayout;
import dev.nightshift.app.files.OutboxLayout;
import dev.nightshift.app.files.Quarantine;
import java.io.IOException;
import java.nio.file.Files;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The directories below {@code nightshift.data-directory}. */
@Configuration(proxyBeanMethods = false)
class FilesConfiguration {

    /**
     * Creates the inbox if necessary, so that there is a place to put files. A data directory that cannot be written to
     * is noticed here and not in the middle of the night.
     */
    FilesConfiguration(NightshiftProperties properties) throws IOException {
        Files.createDirectories(properties.dataDirectory().resolve("inbox"));
    }

    @Bean
    InboxLayout inboxLayout(NightshiftProperties properties) {
        return new InboxLayout(properties.dataDirectory().resolve("inbox"));
    }

    @Bean
    OutboxLayout outboxLayout(NightshiftProperties properties) {
        return new OutboxLayout(properties.dataDirectory().resolve("outbox"));
    }

    @Bean
    ArchiveLayout archiveLayout(NightshiftProperties properties) {
        return new ArchiveLayout(properties.dataDirectory().resolve("archive"));
    }

    @Bean
    Quarantine quarantine(NightshiftProperties properties) {
        return new Quarantine(properties.dataDirectory().resolve("quarantine"));
    }
}
