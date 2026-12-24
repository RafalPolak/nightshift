package dev.nightshift.app.jobs.imports;

import dev.nightshift.framework.fault.RejectedRecordException;
import java.util.Objects;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Tells whether a product exists. Inactive ones count, because stores still sell what is left of them.
 *
 * <p>Known products are remembered in the cache {@value #CACHE} without an expiry date: products are deactivated but never
 * deleted. The cache has to be cleared only when the database itself is replaced, for example by a backup. Unknown
 * products are looked up every time, since the next catalogue may contain them.
 */
@Component
class KnownProducts {

    static final String CACHE = "known-products";

    private final JdbcClient jdbc;
    private final Cache known;

    KnownProducts(JdbcClient jdbc, CacheManager caches) {
        this.jdbc = jdbc;
        this.known = Objects.requireNonNull(caches.getCache(CACHE), "Unknown cache " + CACHE);
    }

    /** @throws RejectedRecordException when there is no such product */
    void require(String sku) {
        if (known.get(sku) != null) {
            return;
        }
        boolean exists = jdbc.sql("SELECT EXISTS (SELECT 1 FROM central.product WHERE sku = :sku)")
                .param("sku", sku)
                .query(Boolean.class)
                .single();
        if (!exists) {
            throw new RejectedRecordException("UNKNOWN_SKU", "There is no product " + sku);
        }
        known.put(sku, true);
    }
}
