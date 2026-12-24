package dev.nightshift.app.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

class BatchConfigurationTest {

    @Test
    void refusesMorePartitionsThanTheConnectionPoolCanServe() {
        assertThatCode(() -> BatchConfiguration.requireEnoughConnections(12, 8)).doesNotThrowAnyException();
        assertThatThrownBy(() -> BatchConfiguration.requireEnoughConnections(11, 8))
                .hasMessage("nightshift.batch.partition-threads=8 needs spring.datasource.hikari.maximum-pool-size"
                        + " of at least 12 but it is 11");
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
}
