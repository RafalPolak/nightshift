package dev.nightshift.app.ops;

import dev.nightshift.app.domain.BusinessDayStatus;
import dev.nightshift.app.domain.DiscrepancyType;
import dev.nightshift.app.domain.ReconType;
import dev.nightshift.app.domain.StoreDayStatus;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.core.simple.JdbcClient.StatementSpec;
import org.springframework.stereotype.Repository;

/** Reads business days and what was found on them. */
@Repository
public class BusinessDayQueries {

    /** A business day and how far it has come. */
    public record Day(
            LocalDate businessDate,
            BusinessDayStatus status,
            Instant openedAt,
            @Nullable Instant closedAt) {}

    /**
     * A store on a business day. Figures are missing until the day has been posted.
     *
     * @param note what is wrong with the store's files
     */
    public record StoreDay(
            String storeId,
            String name,
            StoreDayStatus delivery,
            @Nullable String note,
            @Nullable BigDecimal grossAmount,
            @Nullable Integer transactions,
            @Nullable BigDecimal shrinkageValue,
            @Nullable Integer discrepancies) {}

    /** A difference that a reconciliation has found. */
    public record DiscrepancyRow(
            ReconType reconType,
            String storeId,
            String itemKey,
            DiscrepancyType type,
            @Nullable BigDecimal expected,
            @Nullable BigDecimal actual,
            @Nullable BigDecimal valueAtCost) {}

    /** A record that was set aside, with its place in the source file. */
    public record Reject(
            String sourceFile, long sourcePosition, String reason, String message, String rawText, String jobName) {}

    /** @param total number of entries on all pages */
    public record Page<T>(List<T> items, int page, int size, long total) {}

    private final JdbcClient jdbc;

    BusinessDayQueries(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** The latest business days, newest first. */
    public List<Day> findLatest(int limit) {
        return jdbc.sql("SELECT business_date, status, opened_at, closed_at FROM ops.business_day"
                        + " ORDER BY business_date DESC LIMIT :limit")
                .param("limit", limit)
                .query(BusinessDayQueries::toDay)
                .list();
    }

    /** @throws NotFoundException when the day has never been started */
    public Day get(LocalDate date) {
        return jdbc.sql("SELECT business_date, status, opened_at, closed_at FROM ops.business_day"
                        + " WHERE business_date = :date")
                .param("date", date)
                .query(BusinessDayQueries::toDay)
                .optional()
                .orElseThrow(() -> new NotFoundException("Business day " + date + " has not been processed"));
    }

    /** All stores that were expected on a day, in the order of their ids. */
    public List<StoreDay> findStores(LocalDate date) {
        return jdbc.sql("""
                        SELECT d.store_id, s.name, d.status AS delivery, d.note, m.gross_amount,
                               m.transaction_count AS transactions, m.shrinkage_value,
                               m.discrepancy_count AS discrepancies
                        FROM ops.store_day_status d
                        JOIN central.store s USING (store_id)
                        LEFT JOIN central.store_day_summary m USING (business_date, store_id)
                        WHERE d.business_date = :date
                        ORDER BY d.store_id""").param("date", date).query(StoreDay.class).list();
    }

    /**
     * @param page starts at 0
     * @throws NotFoundException when the day has never been started, to tell it from a day without findings
     */
    public Page<DiscrepancyRow> findDiscrepancies(LocalDate date, int page, int size) {
        get(date);
        List<DiscrepancyRow> rows =
                paged("""
                        SELECT recon_type, store_id, item_key, discrepancy_type AS type, expected, actual, value_at_cost
                        FROM central.recon_discrepancy WHERE business_date = :date
                        ORDER BY recon_type, store_id, item_key""", date, page, size).query(DiscrepancyRow.class).list();
        return new Page<>(rows, page, size, count("central.recon_discrepancy", date));
    }

    /**
     * @param page starts at 0
     * @throws NotFoundException when the day has never been started, to tell it from a day without rejects
     */
    public Page<Reject> findRejects(LocalDate date, int page, int size) {
        get(date);
        List<Reject> rows = paged("""
                        SELECT source_file, source_position, reason, message, raw_text, job_name
                        FROM ops.reject_record WHERE business_date = :date
                        ORDER BY source_file, source_position, job_name""", date, page, size).query(Reject.class).list();
        return new Page<>(rows, page, size, count("ops.reject_record", date));
    }

    private StatementSpec paged(String sql, LocalDate date, int page, int size) {
        return jdbc.sql(sql + " LIMIT :size OFFSET :offset")
                .param("date", date)
                .param("size", size)
                .param("offset", (long) page * size);
    }

    private long count(String table, LocalDate date) {
        return jdbc.sql("SELECT count(*) FROM " + table + " WHERE business_date = :date")
                .param("date", date)
                .query(Long.class)
                .single();
    }

    private static Day toDay(ResultSet row, int index) throws SQLException {
        Timestamp closedAt = row.getTimestamp("closed_at");
        return new Day(
                row.getObject("business_date", LocalDate.class),
                BusinessDayStatus.valueOf(row.getString("status")),
                row.getTimestamp("opened_at").toInstant(),
                closedAt == null ? null : closedAt.toInstant());
    }
}
