package dev.nightshift.app;

import static org.assertj.core.api.Assertions.assertThat;

import dev.nightshift.app.domain.BusinessDayStatus;
import dev.nightshift.app.domain.FileStatus;
import dev.nightshift.app.domain.InventoryFormat;
import dev.nightshift.app.domain.ReconType;
import dev.nightshift.app.domain.SalesFormat;
import dev.nightshift.app.domain.StoreDayStatus;
import dev.nightshift.app.domain.TaxCode;
import dev.nightshift.app.domain.TenderType;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.transaction.annotation.Transactional;

/** The database schema fits the code and the version of Spring Batch. */
@IntegrationTest
class MigrationIT {

    @Autowired
    private JdbcTemplate jdbc;

    /** Fails after an upgrade that changes the metadata tables, which then needs a migration. */
    @Test
    @Transactional
    void batchTablesAreThoseOfTheSpringBatchVersionInUse() {
        jdbc.execute("CREATE SCHEMA expected");
        jdbc.execute("SET LOCAL search_path TO expected");
        ScriptUtils.executeSqlScript(
                DataSourceUtils.getConnection(jdbc.getDataSource()),
                new ClassPathResource("org/springframework/batch/core/schema-postgresql.sql"));

        assertThat(columnsOf("batch")).hasSizeGreaterThan(40).isEqualTo(columnsOf("expected"));
        assertThat(constraintsOf("batch")).hasSizeGreaterThan(8).isEqualTo(constraintsOf("expected"));
        assertThat(sequencesOf("batch")).hasSize(3).isEqualTo(sequencesOf("expected"));
    }

    @Test
    void identifiersAreSortedTheWayJavaSortsThem() {
        List<String> others = jdbc.queryForList(
                "SELECT table_schema || '.' || table_name || '.' || column_name FROM information_schema.columns"
                        + " WHERE table_schema IN ('central', 'ops', 'staging')"
                        + " AND column_name IN ('store_id', 'sku', 'register_id', 'tender_type', 'tax_code', 'txn_id',"
                        + " 'item_key', 'file_key') AND collation_name IS DISTINCT FROM 'C'",
                String.class);

        assertThat(others).isEmpty();
    }

    @Test
    void tablesAcceptExactlyTheValuesTheCodeKnows() {
        assertThat(allowedValues("ops.business_day", "status")).isEqualTo(names(BusinessDayStatus.values()));
        assertThat(allowedValues("central.store", "sales_format")).isEqualTo(names(SalesFormat.values()));
        assertThat(allowedValues("central.store", "inventory_format")).isEqualTo(names(InventoryFormat.values()));
        assertThat(allowedValues("ops.store_day_status", "status")).isEqualTo(names(StoreDayStatus.values()));
        assertThat(allowedValues("ops.file_registry", "status")).isEqualTo(names(FileStatus.values()));
        assertThat(allowedValues("central.recon_discrepancy", "recon_type")).isEqualTo(names(ReconType.values()));
        assertThat(jdbc.queryForList("SELECT tax_code FROM central.tax_code ORDER BY tax_code", String.class))
                .isEqualTo(names(TaxCode.values()));
    }

    /** The export fails when an account is missing, so a new tax code or means of payment needs one. */
    @Test
    void everyKindOfPostingHasAnAccount() {
        List<String> needed = new ArrayList<>(List.of("CASH_DIFFERENCE", "UNRECONCILED"));
        names(TenderType.values()).forEach(type -> needed.add("TENDER_" + type));
        names(TaxCode.values()).forEach(code -> needed.add("REVENUE_" + code));
        jdbc.queryForList("SELECT 'TAX_' || tax_code FROM central.tax_code WHERE rate > 0", String.class)
                .forEach(needed::add);

        assertThat(jdbc.queryForList("SELECT posting FROM central.ledger_account", String.class))
                .containsExactlyInAnyOrderElementsOf(needed);
    }

    private List<String> columnsOf(String schema) {
        return jdbc.queryForList(
                "SELECT concat_ws(' ', table_name, column_name, data_type, character_maximum_length, is_nullable, column_default)"
                        + " FROM information_schema.columns WHERE table_schema = ? ORDER BY 1",
                String.class,
                schema);
    }

    private List<String> constraintsOf(String schema) {
        return jdbc
                .queryForList(
                        "SELECT concat_ws(' ', c.conrelid::regclass::text, replace(pg_get_constraintdef(c.oid), n.nspname || '.', ''))"
                                + " FROM pg_constraint c JOIN pg_namespace n ON n.oid = c.connamespace"
                                + " WHERE n.nspname = ? AND c.contype <> 'n' ORDER BY 1",
                        String.class,
                        schema)
                .stream()
                .map(constraint -> constraint.replaceFirst("^" + schema + "\\.", ""))
                .sorted()
                .toList();
    }

    private List<String> sequencesOf(String schema) {
        return jdbc.queryForList(
                "SELECT sequence_name || ' ' || maximum_value || ' ' || cycle_option FROM information_schema.sequences"
                        + " WHERE sequence_schema = ? ORDER BY 1",
                String.class,
                schema);
    }

    private List<String> allowedValues(String table, String column) {
        return jdbc.queryForList(
                "SELECT m[1] FROM pg_constraint c, regexp_matches(pg_get_constraintdef(c.oid), '''([A-Z_]+)''', 'g') m"
                        + " WHERE c.conrelid = ?::regclass AND c.contype = 'c' AND pg_get_constraintdef(c.oid) LIKE ? ORDER BY 1",
                String.class,
                table,
                "%(" + column + " = %");
    }

    private static List<String> names(Enum<?>... values) {
        return Arrays.stream(values).map(Enum::name).sorted().toList();
    }
}
