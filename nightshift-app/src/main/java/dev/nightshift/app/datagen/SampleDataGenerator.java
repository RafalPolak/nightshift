package dev.nightshift.app.datagen;

import dev.nightshift.app.domain.InventoryFormat;
import dev.nightshift.app.domain.SalesFormat;
import dev.nightshift.app.files.FileType;
import dev.nightshift.app.files.InboxLayout;
import dev.nightshift.app.files.InventoryInput;
import dev.nightshift.app.files.Manifest;
import dev.nightshift.app.files.OpeningStockInput;
import dev.nightshift.app.files.ProductInput;
import dev.nightshift.app.files.SalesInput;
import dev.nightshift.app.files.StoreInput;
import dev.nightshift.framework.io.Checksums;
import dev.nightshift.framework.io.LineFormat;
import dev.nightshift.framework.io.RecordLayout;
import dev.nightshift.framework.params.BusinessDate;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.stream.Collectors;
import tools.jackson.core.StreamWriteFeature;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.json.JsonMapper;

/** Writes an inbox with the files of several stores and days. */
public final class SampleDataGenerator {

    private static final List<String> STORE_NAMES =
            List.of("Riverside", "Old Town", "Harbour", "Airport", "Northgate", "Lakeside");
    private static final JsonMapper JSON = JsonMapper.builder()
            .disable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
            .enable(StreamWriteFeature.WRITE_BIGDECIMAL_AS_PLAIN)
            .build();

    private final SampleDataOptions options;
    private final InboxLayout inbox;
    private final Catalogue catalogue;
    private final List<StoreInput> stores = new ArrayList<>();
    private final List<int[]> stock = new ArrayList<>();

    public SampleDataGenerator(SampleDataOptions options) {
        this.options = options;
        this.inbox = new InboxLayout(options.out());
        this.catalogue = new Catalogue(options.seed());
        for (int number = 1; number <= options.stores(); number++) {
            stores.add(store(number));
            Random random = new Random(options.seed() + 31L * number);
            stock.add(random.ints(catalogue.size(), 0, 1)
                    .map(i -> 60 + random.nextInt(120))
                    .toArray());
        }
    }

    /** Writes all days in order, because each one continues with the stock of the day before. */
    public void run() {
        writeOpeningStock();
        for (int day = 0; day < options.days(); day++) {
            BusinessDate date = new BusinessDate(options.firstDay().plusDays(day));
            List<ProductInput> products = catalogue.onDay(day);
            write(inbox.headquartersFile(FileType.STORES, date), csv(StoreInput.class, stores));
            write(inbox.headquartersFile(FileType.PRODUCTS, date), csv(ProductInput.class, products));
            boolean defects = options.defects() && day == options.days() - 1;
            for (int i = 0; i < stores.size(); i++) {
                Random random = new Random(options.seed() + 1_000_003L * (i + 1) + 7_919L * (day + 1));
                StoreDay storeDay = new StoreDay(
                        stores.get(i),
                        date.value(),
                        catalogue,
                        products,
                        stock.get(i),
                        options.linesPerStore(),
                        random);
                if (defects) {
                    PlantedDefects.applyToCounts(storeDay, stock.get(i));
                }
                writeStore(storeDay, date, defects);
            }
        }
    }

    private void writeOpeningStock() {
        List<OpeningStockInput> lines = new ArrayList<>();
        for (int i = 0; i < stores.size(); i++) {
            for (int p = 0; p < catalogue.size(); p++) {
                lines.add(new OpeningStockInput(
                        stores.get(i).storeId(), catalogue.product(p).sku(), stock.get(i)[p]));
            }
        }
        BusinessDate firstDay = new BusinessDate(options.firstDay());
        write(inbox.headquartersFile(FileType.OPENING_STOCK, firstDay), csv(OpeningStockInput.class, lines));
    }

    /** Sales, inventory, tender and finally the manifest, which needs the checksums of the others. */
    private void writeStore(StoreDay day, BusinessDate date, boolean defects) {
        String storeId = day.store.storeId();
        List<Manifest.Entry> files = new ArrayList<>();

        SalesFormat salesFormat = day.store.salesFormat();
        List<String> sales = salesFormat == SalesFormat.CSV
                ? csv(SalesInput.class, day.sales)
                : day.sales.stream()
                        .map(LineFormat.fixedWidth(SalesInput.class)::line)
                        .toList();
        int headerLines = salesFormat == SalesFormat.CSV ? 1 : 0;
        if (defects) {
            sales = withBadLines(storeId, sales);
        }
        Path salesFile = inbox.storeFile(FileType.SALES, storeId, date, salesFormat.extension());
        write(salesFile, sales);
        files.add(entry(FileType.SALES, salesFile, sales.size() - headerLines));

        InventoryFormat inventoryFormat = day.store.inventoryFormat();
        Path inventoryFile = inbox.storeFile(FileType.INVENTORY, storeId, date, inventoryFormat.extension());
        write(
                inventoryFile,
                inventoryFormat == InventoryFormat.CSV ? csv(InventoryInput.class, day.inventory) : xml(day.inventory));
        files.add(entry(FileType.INVENTORY, inventoryFile, day.inventory.size()));

        Path tenderFile = inbox.storeFile(FileType.TENDER, storeId, date, "json");
        write(tenderFile, json(day.tenders));
        files.add(entry(FileType.TENDER, tenderFile, day.tenders.size()));

        if (defects) {
            applyToFiles(storeId, date, files, inventoryFile, tenderFile);
        }
        Manifest manifest = new Manifest(
                storeId,
                date.value(),
                date.value()
                        .atTime(LocalTime.of(22, 15))
                        .atZone(ZoneId.of(day.store.timezone()))
                        .toInstant(),
                files);
        write(inbox.storeFile(FileType.MANIFEST, storeId, date, "json"), manifestLines(manifest));
    }

    /** Defects that concern whole files. A file that is missing or damaged is still announced as it was before. */
    private void applyToFiles(
            String storeId, BusinessDate date, List<Manifest.Entry> files, Path inventoryFile, Path tenderFile) {
        try {
            switch (storeId) {
                case PlantedDefects.RESENT_FILE_STORE -> {
                    BusinessDate yesterday = new BusinessDate(date.value().minusDays(1));
                    Path original = inbox.storeFile(FileType.SALES, storeId, yesterday, "csv");
                    Path copy = inbox.storeDirectory(storeId, date).resolve(original.getFileName());
                    List<String> lines = Files.readAllLines(original);
                    write(copy, lines);
                    files.add(entry(FileType.SALES, copy, lines.size() - 1));
                }
                case PlantedDefects.LATE_STORE -> Files.delete(tenderFile);
                case PlantedDefects.CORRUPTED_STORE -> {
                    List<String> lines = new ArrayList<>(Files.readAllLines(inventoryFile));
                    lines.removeLast();
                    write(inventoryFile, lines);
                }
                default -> {}
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Spreads the bad lines evenly over the file. The first line is the header and stays where it is. */
    private static List<String> withBadLines(String storeId, List<String> lines) {
        List<String> result = new ArrayList<>(lines);
        List<String> bad = PlantedDefects.badSalesLines(storeId, lines.get(1));
        int distance = lines.size() / (bad.size() + 1);
        for (int i = 0; i < bad.size(); i++) {
            result.add((i + 1) * distance + i, bad.get(i));
        }
        return result;
    }

    /** Store 0003 counts in XML and store 0005 has old tills, and so has every sixth store after them. */
    private static StoreInput store(int number) {
        String name = number <= STORE_NAMES.size() ? STORE_NAMES.get(number - 1) : "Branch " + number;
        return new StoreInput(
                String.format(Locale.ROOT, "%04d", number),
                name,
                number % 2 == 0 ? "SOUTH" : "NORTH",
                number % 4 == 0 ? "Europe/Lisbon" : "Europe/Berlin",
                number % 6 == 5 ? SalesFormat.FIXED_WIDTH : SalesFormat.CSV,
                number % 6 == 3 ? InventoryFormat.XML : InventoryFormat.CSV,
                true,
                LocalDate.of(2010 + number % 15, 1 + number % 12, 1));
    }

    private static <T extends Record> List<String> csv(Class<T> type, List<T> records) {
        LineFormat<T> format = LineFormat.csv(type);
        List<String> lines = new ArrayList<>();
        lines.add(String.valueOf(format.columnHeader()));
        records.forEach(record -> lines.add(format.line(record)));
        return lines;
    }

    private static List<String> json(List<?> records) {
        return List.of(records.stream().map(JSON::writeValueAsString).collect(Collectors.joining(",\n ", "[", "]")));
    }

    /** Written by hand to have one file per line, which makes differences between two versions readable. */
    private static List<String> manifestLines(Manifest manifest) {
        String entries = manifest.files().stream()
                .map(entry -> "    " + JSON.writeValueAsString(entry))
                .collect(Collectors.joining(",\n"));
        return List.of(
                "{",
                "  \"storeId\": \"" + manifest.storeId() + "\",",
                "  \"businessDate\": \"" + manifest.businessDate() + "\",",
                "  \"generatedAt\": \"" + manifest.generatedAt() + "\",",
                "  \"files\": [",
                entries,
                "  ]",
                "}");
    }

    private static List<String> xml(List<InventoryInput> items) {
        RecordLayout<InventoryInput> layout = RecordLayout.of(InventoryInput.class);
        List<String> lines = new ArrayList<>();
        lines.add("<?xml version=\"1.0\" encoding=\"UTF-8\"?>");
        lines.add("<inventory>");
        for (InventoryInput item : items) {
            StringBuilder line = new StringBuilder("  <item>");
            List<String> values = layout.texts(item);
            for (int i = 0; i < values.size(); i++) {
                String name = layout.names().get(i);
                line.append('<')
                        .append(name)
                        .append('>')
                        .append(values.get(i))
                        .append("</")
                        .append(name)
                        .append('>');
            }
            lines.add(line.append("</item>").toString());
        }
        lines.add("</inventory>");
        return lines;
    }

    private static Manifest.Entry entry(FileType type, Path file, int recordCount) {
        return new Manifest.Entry(type, file.getFileName().toString(), Checksums.sha256(file), recordCount);
    }

    /** Line ends are always a single line feed, so the files and their checksums are the same on every system. */
    private static void write(Path file, List<String> lines) {
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, String.join("\n", lines) + "\n");
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot write " + file, e);
        }
    }
}
