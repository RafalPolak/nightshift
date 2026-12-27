package dev.nightshift.app.jobs.eod;

import dev.nightshift.app.jobs.eod.DaySummary.StoreResult;
import dev.nightshift.framework.params.BusinessDate;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Puts the summary of a day together from what the other jobs have left in the database. */
@Repository
class DaySummaryRepository {

    private final JdbcClient jdbc;

    DaySummaryRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Requires that the day has been posted. */
    DaySummary summarize(BusinessDate date) {
        List<StoreResult> stores = jdbc.sql("""
                        SELECT d.store_id, s.name, d.status AS delivery, d.note AS delivery_note,
                               m.gross_amount, m.tax_amount, m.transaction_count AS transactions, m.average_basket,
                               m.return_rate, m.shrinkage_value, m.discrepancy_count AS discrepancies,
                               (SELECT count(*) FROM ops.reject_record r
                                WHERE r.business_date = d.business_date AND r.file_key = d.store_id) AS rejects
                        FROM ops.store_day_status d
                        JOIN central.store s USING (store_id)
                        JOIN central.store_day_summary m USING (business_date, store_id)
                        WHERE d.business_date = :date
                        ORDER BY d.store_id""")
                .param("date", date.value())
                .query(StoreResult.class)
                .list();
        int masterDataRejects =
                jdbc.sql("""
                        SELECT count(*) FROM ops.reject_record
                        WHERE business_date = :date AND job_name = 'masterDataSyncJob'""").param("date", date.value()).query(Integer.class).single();
        return DaySummary.of(date.value(), stores, masterDataRejects);
    }
}
