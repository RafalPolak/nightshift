package dev.nightshift.app.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

/** Settings and the checks made at startup. */
class BatchConfigurationTest {

    @Test
    void refusesMorePartitionsThanTheConnectionPoolCanServe() {
        assertThatCode(() -> BatchConfiguration.requireEnoughConnections(13, 8)).doesNotThrowAnyException();
        assertThatThrownBy(() -> BatchConfiguration.requireEnoughConnections(12, 8))
                .hasMessage("nightshift.batch.partition-threads=8 needs spring.datasource.hikari.maximum-pool-size"
                        + " of at least 13 but it is 12");
    }

    @Test
    void settingsHaveDefaultsForEverythingButTheDirectory() {
        NightshiftProperties properties = new Binder(new MapConfigurationPropertySource(
                        Map.of("nightshift.data-directory", "/data", "nightshift.batch.retry-delay", "2s")))
                .bind("nightshift", NightshiftProperties.class)
                .get();

        assertThat(properties.dataDirectory()).isEqualTo(Path.of("/data"));
        assertThat(properties.batch().toSettings().retryDelay()).isEqualTo(Duration.ofSeconds(2));
        assertThat(properties.batch().toSettings().chunkSize()).isEqualTo(500);
        assertThat(properties.batch().partitionThreads()).isEqualTo(8);
    }

    @Test
    void createsTheInboxOfANewDataDirectory(@TempDir Path directory) throws IOException {
        NightshiftProperties properties = mock();
        when(properties.dataDirectory()).thenReturn(directory.resolve("new"));

        new FilesConfiguration(properties);

        assertThat(directory.resolve("new/inbox")).isDirectory();
        Path file = Files.writeString(directory.resolve("file"), "not a directory");
        when(properties.dataDirectory()).thenReturn(file);
        assertThatThrownBy(() -> new FilesConfiguration(properties)).isInstanceOf(IOException.class);
    }
}
