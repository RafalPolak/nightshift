package dev.nightshift.app.jobs.eod;

import dev.nightshift.app.domain.BusinessDayStatus;
import dev.nightshift.app.domain.StoreDayStatus;
import dev.nightshift.app.jobs.eod.DaySummary.StoreResult;
import dev.nightshift.app.jobs.eod.DaySummary.Totals;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/** The summary of a day as Markdown, for people. */
final class DaySummaryDocument {

    private DaySummaryDocument() {}

    /** The document ends with what needs attention, unless the day is clean. */
    static String render(DaySummary summary) {
        Totals totals = summary.totals();
        List<String> lines = new ArrayList<>();
        lines.add("# Business day " + summary.businessDate());
        lines.add("");
        lines.add(
                summary.result() == BusinessDayStatus.CLOSED
                        ? "Closed without exceptions."
                        : "**Closed with exceptions**, see below.");
        lines.add("");
        lines.add("| | |");
        lines.add("|---|---:|");
        lines.add("| Revenue including tax | " + money(totals.grossAmount()) + " EUR |");
        lines.add("| Tax | " + money(totals.taxAmount()) + " EUR |");
        lines.add("| Transactions | " + totals.transactions() + " |");
        lines.add("| Shrinkage at cost | " + money(totals.shrinkageValue()) + " EUR |");
        lines.add("| Stores with incomplete delivery | " + totals.incompleteDeliveries() + " |");
        lines.add("| Rejected records | " + totals.rejects() + " |");
        lines.add("| Discrepancies | " + totals.discrepancies() + " |");
        lines.add("");
        lines.add("## Stores");
        lines.add("");
        lines.add(
                "| Store | Revenue EUR | Transactions | Average EUR | Returns | Delivery | Rejects | Discrepancies |");
        lines.add("|---|---:|---:|---:|---:|---|---:|---:|");
        for (StoreResult store : summary.stores()) {
            lines.add("| " + store.storeId() + " " + escaped(store.name()) + " | " + money(store.grossAmount()) + " | "
                    + store.transactions() + " | " + money(store.averageBasket()) + " | "
                    + store.returnRate().movePointRight(2).toPlainString() + "% | " + delivery(store) + " | "
                    + store.rejects() + " | " + store.discrepancies() + " |");
        }
        if (summary.result() != BusinessDayStatus.CLOSED) {
            lines.add("");
            lines.add("## Needs attention");
            lines.add("");
            summary.stores().forEach(store -> addProblems(store, lines));
            int fromHeadquarters = totals.rejects()
                    - summary.stores().stream().mapToInt(StoreResult::rejects).sum();
            if (fromHeadquarters > 0) {
                lines.add("- Headquarters: " + counted(fromHeadquarters, "rejected record", "rejected records"));
            }
        }
        return lines.stream().collect(Collectors.joining("\n", "", "\n"));
    }

    /** One line per store, and none for stores without problems. */
    private static void addProblems(StoreResult store, List<String> lines) {
        List<String> problems = new ArrayList<>();
        if (store.deliveryNote() != null) {
            problems.add(escaped(store.deliveryNote()));
        }
        if (store.rejects() > 0) {
            problems.add(counted(store.rejects(), "rejected record", "rejected records"));
        }
        if (store.discrepancies() > 0) {
            problems.add(counted(store.discrepancies(), "discrepancy", "discrepancies")
                    + (store.shrinkageValue().signum() > 0
                            ? ", shrinkage " + money(store.shrinkageValue()) + " EUR at cost"
                            : ""));
        }
        if (!problems.isEmpty()) {
            lines.add("- " + store.storeId() + " " + escaped(store.name()) + ": " + String.join("; ", problems));
        }
    }

    /** @throws IllegalStateException for a store that was never checked, because that must not look like a result */
    private static String delivery(StoreResult store) {
        return switch (store.delivery()) {
            case VALIDATED -> "complete";
            case LATE -> "incomplete";
            case QUARANTINED -> "unusable file";
            case EXPECTED ->
                throw new IllegalStateException("The delivery of store " + store.storeId() + " has not been checked: "
                        + StoreDayStatus.EXPECTED);
        };
    }

    private static String counted(int number, String one, String several) {
        return number + " " + (number == 1 ? one : several);
    }

    private static String money(BigDecimal amount) {
        return String.format(Locale.ROOT, "%,.2f", amount);
    }

    /** Names and notes contain text from outside, which must not change the structure of the document. */
    private static String escaped(String text) {
        return text.replace("|", "\\|").replaceAll("[\\r\\n]+", " ");
    }
}
