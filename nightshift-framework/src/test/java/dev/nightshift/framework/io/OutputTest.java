package dev.nightshift.framework.io;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.nightshift.framework.io.TableWrite.Match;
import dev.nightshift.framework.params.BusinessDate;
import dev.nightshift.framework.params.RunContext;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.batch.infrastructure.item.Chunk;
import org.springframework.batch.infrastructure.item.ExecutionContext;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcOperations;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;

/** Everything that is written: SQL, lines of text and files that appear only when they are complete. */
class OutputTest {

    record Price(@Width(5) String itemName, @Width(8) BigDecimal unitPrice) {}

    private static final RunContext CONTEXT = new RunContext(BusinessDate.of("2026-12-17"), null);

    @TempDir
    Path directory;

    @Test
    void derivesInsertAndUpsertFromTheRecord() {
        assertThat(TableWrite.insert("s.price", Price.class).sql())
                .isEqualTo("INSERT INTO s.price (item_name, unit_price) VALUES (:item_name, :unit_price)");
        assertThat(TableWrite.upsert("price", Price.class, "item_name").sql())
                .endsWith(" ON CONFLICT (item_name) DO UPDATE SET"
                        + " item_name = EXCLUDED.item_name, unit_price = EXCLUDED.unit_price");
    }

    @ParameterizedTest
    @ValueSource(strings = {"price; DROP TABLE x", "a.b.c", "Price", "", "price "})
    void refusesNamesThatAreNotPlainIdentifiers(String name) {
        assertThatThrownBy(() -> TableWrite.insert(name, Price.class))
                .hasMessageContaining("Not a plain SQL identifier");
        assertThatThrownBy(() -> Match.date(name)).hasMessageContaining("Not a plain SQL identifier");
    }

    @Test
    void upsertNeedsKeysThatExist() {
        assertThatThrownBy(() -> TableWrite.upsert("price", Price.class)).hasMessageContaining("Key columns []");
        assertThatThrownBy(() -> TableWrite.upsert("price", Price.class, "sku"))
                .hasMessageContaining("Key columns [sku]");
    }

    @Test
    void anUpsertCanKeepNewerRows() {
        TableWrite<Price> write = TableWrite.upsert("s.price", Price.class, "item_name");
        NamedParameterJdbcOperations jdbc = mock();
        when(jdbc.batchUpdate(anyString(), any(SqlParameterSource[].class))).thenReturn(new int[] {0});

        assertThat(write.keepingNewer("unit_price").sql()).endsWith(" WHERE s.price.unit_price <= EXCLUDED.unit_price");
        write.keepingNewer("unit_price").write(jdbc, List.of(new Price("a", BigDecimal.ONE)));
        assertThatThrownBy(() -> write.keepingNewer("sku")).hasMessageContaining("'sku' must be one of its columns");
        assertThatThrownBy(() -> TableWrite.insert("price", Price.class).keepingNewer("unit_price"))
                .hasMessageContaining("Only an upsert");
    }

    @Test
    void smallFilesAreReplacedInOneMove() throws Exception {
        Path target = directory.resolve("new/directory/report.json");
        AtomicFiles.write(target, "zażółć");
        AtomicFiles.copy(target, directory.resolve("copy.json"));
        AtomicFiles.write(target, "second");

        assertThat(target).hasContent("second");
        assertThat(directory.resolve("copy.json")).hasContent("zażółć");
        assertThat(target.getParent())
                .isDirectoryNotContaining(file -> file.toString().endsWith(".part"));
        assertThatThrownBy(() -> AtomicFiles.copy(directory.resolve("missing"), target))
                .isInstanceOf(UncheckedIOException.class);
    }

    @Test
    void aFileThatCouldNotBeCompletedLeavesNoTrace() throws Exception {
        Path target = Files.writeString(directory.resolve("report.json"), "old");

        assertThatThrownBy(() -> AtomicFiles.publish(target, part -> {
                    Files.writeString(part, "half");
                    throw new IOException("disk full");
                }))
                .hasMessageContaining("report.json")
                .hasRootCauseMessage("disk full");

        assertThat(target).hasContent("old");
        assertThat(directory).isDirectoryNotContaining(file -> file.toString().endsWith(".part"));
    }

    @Test
    void noticesRowsThatWereNotWritten() {
        NamedParameterJdbcOperations jdbc = mock();
        when(jdbc.batchUpdate(anyString(), any(SqlParameterSource[].class))).thenReturn(new int[] {1, 0});
        TableWrite<Price> write = TableWrite.insert("price", Price.class);
        Price price = new Price("a", BigDecimal.ONE);

        assertThatThrownBy(() -> write.write(jdbc, List.of(price, price)))
                .isInstanceOf(EmptyResultDataAccessException.class);
    }

    @Test
    void doesNotTouchTheDatabaseWithoutNeed() {
        NamedParameterJdbcOperations jdbc = mock();
        TableWrite<Price> write = TableWrite.insert("price", Price.class);

        write.write(jdbc, List.of());

        assertThat(write.clear(jdbc, CONTEXT)).isZero();
        verifyNoInteractions(jdbc);
        assertThatThrownBy(() -> write.replacing(Match.key("item_name")).clear(jdbc, CONTEXT))
                .hasMessageContaining("no key");
    }

    @Test
    void csvQuotesOnlyWhatNeedsIt() {
        LineFormat<Price> csv = LineFormat.csv(Price.class);

        assertThat(csv.columnHeader()).isEqualTo("itemName,unitPrice");
        assertThat(csv.line(new Price("a b", new BigDecimal("37.40")))).isEqualTo("a b,37.40");
        assertThat(csv.line(new Price("a,\"b\"\n", BigDecimal.TEN))).isEqualTo("\"a,\"\"b\"\"\n\",10");
        assertThat(csv.line(new Price("a\rb", BigDecimal.TEN))).isEqualTo("\"a\rb\",10");
    }

    @Test
    void fixedWidthNeverCutsAValueOff() {
        LineFormat<Price> fixed = LineFormat.fixedWidth(Price.class);

        assertThat(fixed.columnHeader()).isNull();
        assertThat(fixed.line(new Price("ab", new BigDecimal("-37.40")))).isEqualTo("ab     -37.40");
        assertThatThrownBy(() -> fixed.line(new Price("abcdef", BigDecimal.ONE)))
                .hasMessageContaining("'abcdef' does not fit into 5 characters of itemName");
    }

    @Test
    void totalsKnowOnlyWhatWasDeclared() {
        ControlTotals<Price> totals = new ControlTotals<>(Map.of("price", Price::unitPrice));

        assertThat(totals.sum("price")).isZero();
        totals.add(new Price("a", new BigDecimal("1.10")));
        totals.add(new Price("b", new BigDecimal("2.20")));

        assertThat(totals.lineCount()).isEqualTo(2);
        assertThat(totals.sum("price")).isEqualByComparingTo("3.30");
        assertThatThrownBy(() -> totals.sum("tax")).hasMessageContaining("Unknown total 'tax'");
    }

    @Test
    void anInterruptedFileLeavesTheOldOneInPlace() throws Exception {
        Path target = Files.writeString(directory.resolve("out.csv"), "old");
        AtomicFileItemWriter<Price> writer = writer(target, false);

        writer.open(new ExecutionContext());
        writer.write(Chunk.of(new Price("a", BigDecimal.ONE)));
        writer.update(new ExecutionContext());
        writer.close();
        writer.close();

        assertThat(target).hasContent("old");
        assertThat(directory).isDirectoryNotContaining(file -> file.toString().endsWith(".part"));
    }

    @Test
    void replacesTheOldFileOnceTheInputIsExhausted() throws Exception {
        Path target = Files.writeString(directory.resolve("out.csv"), "old");
        AtomicFileItemWriter<Price> writer = writer(target, true);

        writer.open(new ExecutionContext());
        writer.write(Chunk.of(new Price("a", BigDecimal.ONE)));
        writer.update(new ExecutionContext());
        writer.update(new ExecutionContext());
        writer.close();

        assertThat(target).hasContent("itemName,unitPrice\na,1");
        assertThatThrownBy(() -> writer.write(Chunk.of(new Price("b", BigDecimal.ONE))))
                .hasMessageContaining("must be open");
    }

    @Test
    void reportsAnOutputDirectoryItCannotUse() throws Exception {
        Path file = Files.writeString(directory.resolve("blocked"), "a file, not a directory");

        assertThatThrownBy(() -> writer(file.resolve("out.csv"), true).open(new ExecutionContext()))
                .isInstanceOf(UncheckedIOException.class);
    }

    @Test
    void reportsATargetItCannotReplace() throws Exception {
        Path target =
                Files.createDirectories(directory.resolve("out.csv/child")).getParent();
        AtomicFileItemWriter<Price> writer = writer(target, true);
        writer.open(new ExecutionContext());

        assertThatThrownBy(() -> writer.update(new ExecutionContext())).hasMessageContaining("Cannot publish");
    }

    private static AtomicFileItemWriter<Price> writer(Path target, boolean exhausted) {
        return new AtomicFileItemWriter<>(
                target,
                LineFormat.csv(Price.class),
                AtomicFileItemWriter.Frame.none(),
                new ControlTotals<>(Map.of()),
                false,
                () -> exhausted);
    }
}
