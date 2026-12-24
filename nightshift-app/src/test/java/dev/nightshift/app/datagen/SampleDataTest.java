package dev.nightshift.app.datagen;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.nightshift.app.NightshiftApplication;
import dev.nightshift.app.domain.InventoryFormat;
import dev.nightshift.app.domain.SalesFormat;
import dev.nightshift.app.domain.TenderType;
import dev.nightshift.app.domain.TxnType;
import dev.nightshift.app.files.FileType;
import dev.nightshift.app.files.InboxLayout;
import dev.nightshift.app.files.InventoryInput;
import dev.nightshift.app.files.Manifest;
import dev.nightshift.app.files.OpeningStockInput;
import dev.nightshift.app.files.ProductInput;
import dev.nightshift.app.files.SalesInput;
import dev.nightshift.app.files.StoreInput;
import dev.nightshift.app.files.TenderInput;
import dev.nightshift.framework.fault.RejectedRecordException;
import dev.nightshift.framework.io.Checksums;
import dev.nightshift.framework.io.FileFormat;
import dev.nightshift.framework.io.RawRecord;
import dev.nightshift.framework.io.RecordLayout;
import dev.nightshift.framework.params.BusinessDate;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.batch.infrastructure.item.ExecutionContext;
import org.springframework.batch.infrastructure.item.ItemStreamReader;
import tools.jackson.databind.json.JsonMapper;

/** Reads the example data the way the jobs will, and does the books a second time, independent of the generator. */
class SampleDataTest {

    private static final Path COMMITTED = Path.of("..", "sample-data", "inbox");
    private static final BigDecimal CASH_TOLERANCE = new BigDecimal("0.50");

    private final Validator validator =
            Validation.buildDefaultValidatorFactory().getValidator();

    @TempDir
    private Path directory;

    @Test
    void committedFilesAreExactlyWhatTheGeneratorWrites() throws IOException {
        NightshiftApplication.main(new String[] {"generate", "--out=" + directory});

        assertThat(contentOf(directory)).isEqualTo(contentOf(COMMITTED));
    }

    @Test
    void theFirstDayIsClean() throws Exception {
        assertThat(audit(COMMITTED, BusinessDate.of("2026-12-16"), openingStock()))
                .isEmpty();
    }

    @Test
    void theSecondDayHasExactlyThePlantedDefects() throws Exception {
        BusinessDate firstDay = BusinessDate.of("2026-12-16");
        Map<String, Integer> stock = openingStock();
        audit(COMMITTED, firstDay, stock);

        assertThat(audit(COMMITTED, BusinessDate.of("2026-12-17"), stock))
                .containsExactlyInAnyOrder(
                        "0001 SALES line 79: INVALID_UNIT_PRICE",
                        "0001 SALES line 158: INVALID_QUANTITY",
                        "0001 SALES line 237: MALFORMED_LINE",
                        "0001 SALES line 316: unknown product XXX-9999",
                        "0001 SALES line 395: MALFORMED_LINE",
                        "0001 SALES line 474: INVALID_TXN_ID",
                        "0001 SALES line 553: INVALID_TIMESTAMP",
                        "0001 SALES line 632: INVALID_TENDER_TYPE",
                        "0002 SALES line 141: unknown product XXX-9999",
                        "0002 SALES line 282: INVALID_QUANTITY",
                        "0002 SALES line 423: INVALID_TAX_CODE",
                        "0002 SALES line 564: duplicate",
                        "0002 SALES_0002_20261216.csv belongs to another day",
                        "0002 R02/CASH differs by -37.40",
                        "0003 GRO-0001 differs by -10",
                        "0003 GRO-0002 differs by -10",
                        "0003 GRO-0003 differs by -10",
                        "0004 TENDER_0004_20261217.json is missing",
                        "0006 INVENTORY_0006_20261217.csv has another checksum");
    }

    @Test
    void largerDataWithoutDefectsIsCleanOnAllDays() throws Exception {
        SampleDataCommand.run(
                "--out=" + directory,
                "--first-day=2027-02-27",
                "--days=3",
                "--stores=13",
                "--lines-per-store=60",
                "--defects=false",
                "--seed=7");

        Map<String, Integer> stock = openingStock(directory, BusinessDate.of("2027-02-27"));
        for (String day : List.of("2027-02-27", "2027-02-28", "2027-03-01")) {
            assertThat(new InboxLayout(directory).day(BusinessDate.of(day))).isDirectoryContaining(Files::isDirectory);
            assertThat(audit(directory, BusinessDate.of(day), stock)).as(day).isEmpty();
        }
    }

    @Test
    void aStoreWithoutSalesStillSendsAllFiles() throws Exception {
        SampleDataCommand.run("--out=" + directory, "--days=1", "--stores=1", "--lines-per-store=0", "--defects=false");

        BusinessDate day = BusinessDate.of("2026-12-16");
        assertThat(audit(directory, day, openingStock(directory, day))).isEmpty();
        assertThat(new InboxLayout(directory).storeFile(FileType.TENDER, "0001", day, "json"))
                .hasContent("[]");
    }

    @Test
    void theCatalogueChangesOnTheSecondDay() throws Exception {
        InboxLayout inbox = new InboxLayout(COMMITTED);
        Map<String, ProductInput> first = products(inbox, BusinessDate.of("2026-12-16"));
        Map<String, ProductInput> second = products(inbox, BusinessDate.of("2026-12-17"));

        assertThat(first).hasSize(120).containsKey("BOO-0015");
        assertThat(second).hasSize(119).doesNotContainKey("BOO-0015");
        assertThat(second.get("GRO-0001")
                        .retailPrice()
                        .subtract(first.get("GRO-0001").retailPrice()))
                .isEqualByComparingTo("0.10");
        assertThat(first.values()).allMatch(product -> product.retailPrice().compareTo(product.unitCost()) > 0);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "--days=0",
                "--stores=0",
                "--stores=10000",
                "--lines-per-store=-1",
                "--days=1",
                "--stores=5",
                "--lines-per-store=99",
                "--unknown=1",
                "days=2",
                "--days"
            })
    void refusesOptionsThatMakeNoSense(String option) {
        assertThatThrownBy(() -> SampleDataOptions.parse(option)).isInstanceOf(IllegalArgumentException.class);
    }

    // ---- the audit
    // ---------------------------------------------------------------------------------------------------

    /** Checks all files of a day and returns what is wrong. Updates the stock to the counted quantities. */
    private List<String> audit(Path root, BusinessDate date, Map<String, Integer> stock) throws Exception {
        InboxLayout inbox = new InboxLayout(root);
        // Products that are no longer listed can still be in stock.
        Set<String> skus = stock.keySet().stream().map(key -> key.substring(5)).collect(Collectors.toSet());
        List<String> findings = new ArrayList<>();
        for (StoreInput store : read(
                inbox.headquartersFile(FileType.STORES, date), FileFormat.csv(), StoreInput.class, findings, "hq")) {
            auditStore(inbox, date, store, skus, stock, findings);
        }
        return findings;
    }

    private void auditStore(
            InboxLayout inbox,
            BusinessDate date,
            StoreInput store,
            Set<String> skus,
            Map<String, Integer> stock,
            List<String> findings)
            throws Exception {
        String id = store.storeId();
        Set<String> usable = auditManifest(inbox, date, id, findings);

        Map<String, BigDecimal> takings = new TreeMap<>();
        Map<String, Integer> sold = new HashMap<>();
        Set<String> lines = new HashSet<>();
        SalesFormat format = store.salesFormat();
        List<Numbered<SalesInput>> sales = readNumbered(
                inbox.storeFile(FileType.SALES, id, date, format.extension()),
                format.fileFormat(),
                SalesInput.class,
                findings,
                id + " SALES");
        for (Numbered<SalesInput> numbered : sales) {
            SalesInput line = numbered.value();
            if (!skus.contains(line.sku())) {
                findings.add(id + " SALES line " + numbered.position() + ": unknown product " + line.sku());
            } else if (!lines.add(line.txnId() + "/" + line.lineNo())) {
                findings.add(id + " SALES line " + numbered.position() + ": duplicate");
            } else if (line.txnType() != TxnType.VOID) {
                int sign = line.txnType() == TxnType.SALE ? 1 : -1;
                BigDecimal amount = line.unitPrice()
                        .multiply(BigDecimal.valueOf(line.quantity()))
                        .subtract(line.discount())
                        .multiply(BigDecimal.valueOf(sign));
                takings.merge(line.registerId() + "/" + line.tenderType(), amount, BigDecimal::add);
                sold.merge(line.sku(), sign * line.quantity(), Integer::sum);
            }
        }

        Path tenderFile = inbox.storeFile(FileType.TENDER, id, date, "json");
        if (usable.contains(tenderFile.getFileName().toString())) {
            for (TenderInput tender :
                    read(tenderFile, FileFormat.json(), TenderInput.class, findings, id + " TENDER")) {
                String key = tender.registerId() + "/" + tender.tenderType();
                BigDecimal expected = takings.remove(key);
                BigDecimal difference = tender.amount().subtract(expected == null ? BigDecimal.ZERO : expected);
                BigDecimal tolerance = tender.tenderType() == TenderType.CASH ? CASH_TOLERANCE : BigDecimal.ZERO;
                if (difference.abs().compareTo(tolerance) > 0) {
                    // The cents a till may be off are not part of the planted amount.
                    findings.add(id + " " + key + " differs by "
                            + (difference.add(new BigDecimal("37.40")).abs().compareTo(CASH_TOLERANCE) <= 0
                                    ? "-37.40"
                                    : difference));
                }
            }
            takings.forEach((key, amount) -> findings.add(id + " " + key + " has no tender"));
        }

        InventoryFormat inventoryFormat = store.inventoryFormat();
        Path inventoryFile = inbox.storeFile(FileType.INVENTORY, id, date, inventoryFormat.extension());
        if (usable.contains(inventoryFile.getFileName().toString())) {
            for (InventoryInput item : read(
                    inventoryFile, inventoryFormat.fileFormat(), InventoryInput.class, findings, id + " INVENTORY")) {
                String key = id + "/" + item.sku();
                int expected =
                        stock.get(key) + item.receivedQty() + item.adjustmentQty() - sold.getOrDefault(item.sku(), 0);
                if (expected != item.countedQty()) {
                    findings.add(id + " " + item.sku() + " differs by " + (item.countedQty() - expected));
                }
                stock.put(key, item.countedQty());
            }
        }
    }

    /** Compares the manifest with the directory and returns the names of the files that can be used. */
    private static Set<String> auditManifest(InboxLayout inbox, BusinessDate date, String id, List<String> findings)
            throws IOException {
        Path manifestFile = inbox.storeFile(FileType.MANIFEST, id, date, "json");
        Manifest manifest = JsonMapper.shared().readValue(manifestFile.toFile(), Manifest.class);
        assertThat(manifest.storeId()).isEqualTo(id);
        assertThat(manifest.businessDate()).isEqualTo(date.value());
        assertThat(manifest.generatedAt()).isBetween(date + "T00:00:00Z", date + "T23:59:59Z");
        Set<String> usable = new HashSet<>();
        for (Manifest.Entry entry : manifest.files()) {
            Path file = inbox.storeDirectory(id, date).resolve(entry.name());
            if (!Files.exists(file)) {
                findings.add(id + " " + entry.name() + " is missing");
            } else if (!Checksums.sha256(file).equals(entry.sha256())) {
                findings.add(id + " " + entry.name() + " has another checksum");
            } else if (!entry.name().contains(date.compact())) {
                findings.add(id + " " + entry.name() + " belongs to another day");
            } else {
                usable.add(entry.name());
            }
        }
        Set<String> announced =
                manifest.files().stream().map(Manifest.Entry::name).collect(Collectors.toCollection(HashSet::new));
        announced.add(manifestFile.getFileName().toString());
        try (Stream<Path> files = Files.list(inbox.storeDirectory(id, date))) {
            assertThat(files.map(file -> file.getFileName().toString())).isSubsetOf(announced);
        }
        return usable;
    }

    private Map<String, Integer> openingStock() throws Exception {
        return openingStock(COMMITTED, BusinessDate.of("2026-12-16"));
    }

    private Map<String, Integer> openingStock(Path root, BusinessDate date) throws Exception {
        List<String> findings = new ArrayList<>();
        Map<String, Integer> stock = new HashMap<>();
        Path file = new InboxLayout(root).headquartersFile(FileType.OPENING_STOCK, date);
        read(file, FileFormat.csv(), OpeningStockInput.class, findings, "hq")
                .forEach(line -> stock.put(line.storeId() + "/" + line.sku(), line.quantity()));
        assertThat(findings).isEmpty();
        return stock;
    }

    private Map<String, ProductInput> products(InboxLayout inbox, BusinessDate date) throws Exception {
        List<String> findings = new ArrayList<>();
        Map<String, ProductInput> products = read(
                        inbox.headquartersFile(FileType.PRODUCTS, date),
                        FileFormat.csv(),
                        ProductInput.class,
                        findings,
                        "hq")
                .stream()
                .collect(Collectors.toMap(ProductInput::sku, Function.identity()));
        assertThat(findings).isEmpty();
        return products;
    }

    private record Numbered<T>(long position, T value) {}

    private <T extends Record> List<T> read(
            Path file, FileFormat format, Class<T> type, List<String> findings, String label) throws Exception {
        return readNumbered(file, format, type, findings, label).stream()
                .map(Numbered::value)
                .toList();
    }

    private <T extends Record> List<Numbered<T>> readNumbered(
            Path file, FileFormat format, Class<T> type, List<String> findings, String label) throws Exception {
        RecordLayout<T> layout = RecordLayout.of(type);
        List<Numbered<T>> records = new ArrayList<>();
        ItemStreamReader<RawRecord> reader = format.reader(file, layout);
        try {
            reader.open(new ExecutionContext());
            for (RawRecord raw = reader.read(); raw != null; raw = reader.read()) {
                try {
                    T value = layout.read(raw.fields().get());
                    validator.validate(value).stream().findFirst().ifPresent(violation -> {
                        throw new RejectedRecordException(
                                RecordLayout.reasonFor(
                                        violation.getPropertyPath().toString()),
                                violation.getMessage());
                    });
                    records.add(new Numbered<>(raw.position(), value));
                } catch (RejectedRecordException e) {
                    findings.add(label + " line " + raw.position() + ": " + e.reason());
                }
            }
        } finally {
            reader.close();
        }
        return records;
    }

    private static Map<String, String> contentOf(Path root) throws IOException {
        Map<String, String> content = new TreeMap<>();
        try (Stream<Path> files = Files.walk(root)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                content.put(root.relativize(file).toString(), Checksums.sha256(file));
            }
        }
        return content;
    }
}
