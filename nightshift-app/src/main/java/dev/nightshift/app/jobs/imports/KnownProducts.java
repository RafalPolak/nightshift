package dev.nightshift.app.jobs.imports;

import dev.nightshift.framework.fault.RejectedRecordException;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Tells whether a product exists. Inactive ones count, because stores still sell what is left of them.
 *
 * <p>Known products are remembered without an expiry date: products are deactivated but never deleted. Unknown ones are
 * looked up every time, since the next catalogue may contain them.
 */
@Component
class KnownProducts {

    private final JdbcClient jdbc;
    private final Set<String> known = ConcurrentHashMap.newKeySet();

    KnownProducts(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** @throws RejectedRecordException when there is no such product */
    void require(String sku) {
        if (known.contains(sku)) {
            return;
        }
        boolean exists = jdbc.sql("SELECT EXISTS (SELECT 1 FROM central.product WHERE sku = :sku)")
                .param("sku", sku)
                .query(Boolean.class)
                .single();
        if (!exists) {
            throw new RejectedRecordException("UNKNOWN_SKU", "There is no product " + sku);
        }
        known.add(sku);
    }
}
