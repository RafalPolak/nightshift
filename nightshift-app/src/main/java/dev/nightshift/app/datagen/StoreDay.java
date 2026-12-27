package dev.nightshift.app.datagen;

import dev.nightshift.app.domain.AdjustmentReason;
import dev.nightshift.app.domain.TenderType;
import dev.nightshift.app.domain.TxnType;
import dev.nightshift.app.files.InventoryInput;
import dev.nightshift.app.files.ProductInput;
import dev.nightshift.app.files.SalesInput;
import dev.nightshift.app.files.StoreInput;
import dev.nightshift.app.files.TenderInput;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;

/**
 * One day in one store. Sales, takings and the stock count belong together: without planted defects, takings differ from
 * sales by a few cents of cash at most, and the count matches the stock exactly.
 */
final class StoreDay {

    private static final int REGISTERS = 3;
    private static final int OPENING_MINUTE = 8 * 60;
    private static final int OPEN_MINUTES = 13 * 60;

    final StoreInput store;
    final LocalDate date;
    final List<SalesInput> sales = new ArrayList<>();
    final List<TenderInput> tenders = new ArrayList<>();
    final List<InventoryInput> inventory = new ArrayList<>();

    private final Random random;
    private final List<ProductInput> products;
    private final int[] stock;
    private final Map<String, BigDecimal> takings = new TreeMap<>();
    private final Map<String, Integer> transactions = new TreeMap<>();

    /**
     * @param products the catalogue of the day
     * @param stock stock per product at the start of the day; updated to the stock at the end
     */
    StoreDay(
            StoreInput store,
            LocalDate date,
            Catalogue catalogue,
            List<ProductInput> products,
            int[] stock,
            int targetLines,
            Random random) {
        this.store = store;
        this.date = date;
        this.products = products;
        this.stock = stock;
        this.random = random;

        int[] received = new int[stock.length];
        int[] adjusted = new int[stock.length];
        AdjustmentReason[] reasons = new AdjustmentReason[stock.length];
        for (int i = 0; i < stock.length; i++) {
            boolean restock = stock[i] < catalogue.product(i).reorderPoint() || random.nextInt(10) == 0;
            received[i] = restock ? 24 * (1 + random.nextInt(4)) : 0;
            reasons[i] =
                    random.nextInt(30) == 0 ? AdjustmentReason.values()[1 + random.nextInt(4)] : AdjustmentReason.NONE;
            adjusted[i] = adjustment(reasons[i]);
            stock[i] += received[i];
            if (stock[i] + adjusted[i] < 0) {
                reasons[i] = AdjustmentReason.NONE;
                adjusted[i] = 0;
            }
            stock[i] += adjusted[i];
        }

        for (int number = 1; sales.size() < targetLines; number++) {
            addTransaction(number, OPENING_MINUTE + sales.size() * OPEN_MINUTES / targetLines);
        }
        for (Map.Entry<String, BigDecimal> entry : takings.entrySet()) {
            addTender(entry.getKey(), entry.getValue());
        }
        for (int i = 0; i < stock.length; i++) {
            inventory.add(
                    new InventoryInput(catalogue.product(i).sku(), stock[i], received[i], adjusted[i], reasons[i]));
        }
    }

    /** Corrections of the stock have the sign that belongs to their reason. */
    private int adjustment(AdjustmentReason reason) {
        return switch (reason) {
            case NONE -> 0;
            case DAMAGE, THEFT -> -1 - random.nextInt(3);
            case TRANSFER_IN -> 5 + random.nextInt(10);
            case TRANSFER_OUT -> -5 - random.nextInt(10);
        };
    }

    /** One customer at one till. Of 100 transactions, about 96 are sales, 3 returns and 1 is voided. */
    private void addTransaction(int number, int minute) {
        String register = "R" + twoDigits(1 + random.nextInt(REGISTERS));
        String cashier = "C" + store.storeId().substring(2) + twoDigits(1 + random.nextInt(8));
        int roll = random.nextInt(100);
        TxnType type = roll < 96 ? TxnType.SALE : roll < 99 ? TxnType.RETURN : TxnType.VOID;
        int payment = random.nextInt(100);
        TenderType tender = payment < 65 ? TenderType.CARD : payment < 95 ? TenderType.CASH : TenderType.VOUCHER;
        int lineCount = 1 + random.nextInt(type == TxnType.RETURN ? 2 : 7);
        LocalDateTime time = date.atStartOfDay().plusMinutes(minute).plusSeconds(random.nextInt(60));
        String txnId = store.storeId() + "-" + date.format(DateTimeFormatter.BASIC_ISO_DATE) + "-"
                + String.format(Locale.ROOT, "%05d", number);

        BigDecimal total = BigDecimal.ZERO;
        for (int line = 1; line <= lineCount; line++) {
            int index = random.nextInt(products.size());
            ProductInput product = products.get(index);
            int quantity = 1 + random.nextInt(3);
            if (type == TxnType.SALE && stock[index] < quantity) {
                // Sold out, the customer leaves it.
                continue;
            }
            BigDecimal full = product.retailPrice().multiply(BigDecimal.valueOf(quantity));
            BigDecimal discount = random.nextInt(8) == 0
                    ? full.movePointLeft(1).setScale(2, RoundingMode.HALF_UP)
                    : new BigDecimal("0.00");
            sales.add(new SalesInput(
                    txnId,
                    line,
                    register,
                    cashier,
                    time,
                    type,
                    product.sku(),
                    quantity,
                    product.retailPrice(),
                    discount,
                    product.taxCode(),
                    tender));
            switch (type) {
                case SALE -> {
                    stock[index] -= quantity;
                    total = total.add(full).subtract(discount);
                }
                case RETURN -> {
                    stock[index] += quantity;
                    total = total.subtract(full).add(discount);
                }
                case VOID -> {}
            }
        }
        boolean empty = sales.isEmpty() || !sales.getLast().txnId().equals(txnId);
        if (type != TxnType.VOID && !empty) {
            String key = register + "/" + tender;
            takings.merge(key, total, BigDecimal::add);
            transactions.merge(key, 1, Integer::sum);
        }
    }

    private void addTender(String key, BigDecimal amount) {
        String[] parts = key.split("/");
        TenderType type = TenderType.valueOf(parts[1]);
        // Cash is rarely counted to the cent.
        BigDecimal counted =
                type == TenderType.CASH ? amount.add(BigDecimal.valueOf(random.nextInt(61) - 30, 2)) : amount;
        String batch = type == TenderType.CARD
                ? "B" + date.format(DateTimeFormatter.BASIC_ISO_DATE) + store.storeId() + parts[0]
                : null;
        tenders.add(new TenderInput(
                parts[0], type, counted.setScale(2, RoundingMode.UNNECESSARY), transactions.get(key), batch));
    }

    private static String twoDigits(int value) {
        return String.format(Locale.ROOT, "%02d", value);
    }
}
