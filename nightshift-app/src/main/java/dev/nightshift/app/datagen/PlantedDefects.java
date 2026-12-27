package dev.nightshift.app.datagen;

import dev.nightshift.app.domain.TenderType;
import dev.nightshift.app.files.InventoryInput;
import dev.nightshift.app.files.TenderInput;
import java.math.BigDecimal;
import java.util.List;

/**
 * The defects of the last day. Each one belongs to one store, so that it can be told apart in the results.
 *
 * <ul>
 *   <li>0001 and 0002: sales lines that cannot be accepted. They are added to the regular ones and not included in
 *       takings or stock, so they cause rejects but no differences.
 *   <li>0002: the sales file of the day before is sent again, and 37.40 EUR are missing in the cash of register R02.
 *   <li>0003: ten pieces each of three products are missing in the count.
 *   <li>0004: the tender file is announced in the manifest but missing.
 *   <li>0006: the inventory file was changed after its checksum was taken.
 * </ul>
 */
final class PlantedDefects {

    static final String BAD_LINES_STORE = "0001";
    static final String RESENT_FILE_STORE = "0002";
    static final String SHRINKAGE_STORE = "0003";
    static final String LATE_STORE = "0004";
    static final String CORRUPTED_STORE = "0006";

    private static final BigDecimal MISSING_CASH = new BigDecimal("37.40");
    private static final int MISSING_PIECES = 10;

    private PlantedDefects() {}

    /** Changes what the store counted. The missing pieces are gone, so the next day starts without them. */
    static void applyToCounts(StoreDay day, int[] stock) {
        if (day.store.storeId().equals(RESENT_FILE_STORE)) {
            day.tenders.replaceAll(tender -> tender.registerId().equals("R02") && tender.tenderType() == TenderType.CASH
                    ? new TenderInput(
                            tender.registerId(),
                            tender.tenderType(),
                            tender.amount().subtract(MISSING_CASH),
                            tender.transactionCount(),
                            tender.terminalBatchRef())
                    : tender);
        }
        if (day.store.storeId().equals(SHRINKAGE_STORE)) {
            int planted = 0;
            for (int i = 0; i < stock.length && planted < 3; i++) {
                if (stock[i] >= 5 * MISSING_PIECES) {
                    InventoryInput item = day.inventory.get(i);
                    stock[i] -= MISSING_PIECES;
                    day.inventory.set(
                            i,
                            new InventoryInput(
                                    item.sku(),
                                    stock[i],
                                    item.receivedQty(),
                                    item.adjustmentQty(),
                                    item.adjustmentReason()));
                    planted++;
                }
            }
        }
    }

    /** Spreads bad lines over a CSV file whose first line is the header. */
    static List<String> badSalesLines(String storeId, String validLine) {
        String[] f = validLine.split(",");
        return switch (storeId) {
            case BAD_LINES_STORE ->
                List.of(
                        with(f, 8, "free"),
                        with(f, 7, "-2"),
                        validLine + ",extra",
                        with(f, 6, "XXX-9999"),
                        String.join(",", List.of(f).subList(0, 5)),
                        with(f, 0, ""),
                        with(f, 4, "2026-13-45T10:00"),
                        with(f, 11, "CHEQUE"));
            case RESENT_FILE_STORE ->
                List.of(with(f, 6, "XXX-9999"), with(f, 7, "0"), with(f, 10, "LUXURY"), validLine);
            default -> List.of();
        };
    }

    /** A copy of the line with one field replaced. */
    private static String with(String[] fields, int index, String value) {
        String[] changed = fields.clone();
        // A transaction id of their own keeps these lines from being duplicates of the line they are made from.
        changed[0] = changed[0] + "X";
        changed[index] = value;
        return String.join(",", changed);
    }
}
