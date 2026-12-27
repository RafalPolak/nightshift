package dev.nightshift.app.jobs.intake;

import dev.nightshift.app.domain.BusinessDayRepository;
import dev.nightshift.app.domain.FileStatus;
import dev.nightshift.app.domain.Store;
import dev.nightshift.app.domain.StoreDayStatus;
import dev.nightshift.app.files.FileType;
import dev.nightshift.app.jobs.intake.StoreInspection.InspectedFile;
import dev.nightshift.framework.params.BusinessDate;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Keeps the results of the intake. */
@Repository
class IntakeRepository {

    /** Sales, inventory and tender. */
    private static final int FILES_PER_STORE = 3;

    private final JdbcClient jdbc;
    private final BusinessDayRepository days;
    private final Clock clock;

    IntakeRepository(JdbcClient jdbc, BusinessDayRepository days, Clock clock) {
        this.jdbc = jdbc;
        this.days = days;
        this.clock = clock;
    }

    /** Forgets earlier results of the day and notes which stores are expected to deliver. */
    void prepare(BusinessDate date, List<Store> stores) {
        days.openIfAbsent(date);
        jdbc.sql("DELETE FROM ops.file_registry WHERE business_date = :date")
                .param("date", date.value())
                .update();
        jdbc.sql("DELETE FROM ops.store_day_status WHERE business_date = :date")
                .param("date", date.value())
                .update();
        for (Store store : stores) {
            jdbc.sql(
                            "INSERT INTO ops.store_day_status (business_date, store_id, status) VALUES (:date, :store, 'EXPECTED')")
                    .param("date", date.value())
                    .param("store", store.storeId())
                    .update();
        }
    }

    /** Records the findings about one store. {@link #prepare} must have noted the store before. */
    void save(BusinessDate date, StoreInspection inspection) {
        jdbc.sql("""
                        UPDATE ops.store_day_status SET status = :status, note = :note
                        WHERE business_date = :date AND store_id = :store""")
                .param("status", inspection.status().name())
                .param("note", inspection.note())
                .param("date", date.value())
                .param("store", inspection.storeId())
                .update();
        for (InspectedFile file : inspection.files()) {
            jdbc.sql("""
                            INSERT INTO ops.file_registry (business_date, store_id, file_type, file_name, sha256,
                                                           record_count, status, reason, registered_at)
                            VALUES (:date, :store, :type, :name, :sha256, :count, :status, :reason, :now)""")
                    .param("date", date.value())
                    .param("store", inspection.storeId())
                    .param("type", file.type().name())
                    .param("name", file.name())
                    .param("sha256", file.sha256())
                    .param("count", file.recordCount())
                    .param("status", file.status().name())
                    .param("reason", file.reason())
                    .param("now", OffsetDateTime.now(clock))
                    .update();
        }
    }

    /**
     * Finds a sales file with the same content that the store has delivered before, and describes it. Other files
     * and empty sales files can rightly be the same on two days.
     */
    Optional<String> findAcceptedSales(String storeId, String sha256) {
        return jdbc.sql("""
                        SELECT file_name || ' of ' || business_date FROM ops.file_registry
                        WHERE store_id = :store AND sha256 = :sha256 AND file_type = 'SALES' AND record_count > 0
                          AND status IN ('VALID', 'PROCESSED')""")
                .param("store", storeId)
                .param("sha256", sha256)
                .query(String.class)
                .optional();
    }

    /** Counts files and not stores, because each file is imported on its own. */
    Completeness completeness(BusinessDate date) {
        return jdbc.sql("""
                        SELECT (SELECT count(*) FROM ops.store_day_status WHERE business_date = :date) * :perStore
                                   AS expected_files,
                               (SELECT count(*) FROM ops.file_registry
                                WHERE business_date = :date AND status IN ('VALID', 'PROCESSED')) AS valid_files""")
                .param("date", date.value())
                .param("perStore", FILES_PER_STORE)
                .query(Completeness.class)
                .single();
    }

    /** All stores of the day with their files, in the order of store id and file name. */
    List<StoreInspection> findInspections(BusinessDate date) {
        Map<String, List<InspectedFile>> files = jdbc
                .sql("""
                        SELECT store_id, file_type, file_name, sha256, record_count, status, reason
                        FROM ops.file_registry WHERE business_date = :date ORDER BY store_id, file_name COLLATE "C\"""")
                .param("date", date.value())
                .query((row, index) -> Map.entry(
                        row.getString("store_id"),
                        new InspectedFile(
                                FileType.valueOf(row.getString("file_type")),
                                row.getString("file_name"),
                                row.getString("sha256"),
                                row.getInt("record_count"),
                                FileStatus.valueOf(row.getString("status")),
                                row.getString("reason"))))
                .list()
                .stream()
                .collect(Collectors.groupingBy(
                        Map.Entry::getKey, Collectors.mapping(Map.Entry::getValue, Collectors.toList())));
        return jdbc.sql(
                        "SELECT store_id, status, note FROM ops.store_day_status WHERE business_date = :date ORDER BY store_id")
                .param("date", date.value())
                .query((row, index) -> new StoreInspection(
                        row.getString("store_id"),
                        StoreDayStatus.valueOf(row.getString("status")),
                        row.getString("note"),
                        files.getOrDefault(row.getString("store_id"), List.of())))
                .list();
    }
}
