package dev.nightshift.app.domain;

import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Reads stores from the central database. */
@Repository
public class StoreRepository {

    private final JdbcClient jdbc;

    public StoreRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** The stores that are expected to deliver files, in the order of their ids. */
    public List<Store> findActive() {
        return jdbc.sql("SELECT * FROM central.store WHERE active ORDER BY store_id")
                .query(Store.class)
                .list();
    }
}
