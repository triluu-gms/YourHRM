package vn.yourhrm.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import vn.yourhrm.saas.api.TenantExportContributor;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Reusable contract of a {@link TenantExportContributor} (BR-SAAS-018, D-dev2-02): every module that supplies the clear
 * values of its encrypted / pii:P3 columns to the full tenant export extends this class, seeds one row with every
 * supplied column set in each of two tenants and gives the expected clear values. The contract checks what the export
 * relies on:
 * <ul>
 * <li>the table is part of the export, has an {@code id}, and every supplied column exists and is one the platform
 * cannot read itself (bytea or pii:P3) — the same rules as {@code TenantExportCoverage}; no {@code *_bidx} and no
 * column it declares excluded by design (SAAS-P2C-01/02);</li>
 * <li>called in the tenant's context with no user (as the export worker does), it returns exactly the expected clear
 * values for the asked row;</li>
 * <li>a row of another tenant, asked by id, is never returned; neither is a row that was not asked for;</li>
 * <li>an empty page returns nothing.</li>
 * </ul>
 * Guide: {@code docs/02-architecture/tenant-export-contributor-spi.md}.
 */
public abstract class TenantExportContributorContract extends IntegrationTest {

    /** One seeded row: its id and the clear value of each supplied column. */
    public record Seeded(UUID rowId, Map<String, Object> clearValues) {
    }

    protected abstract TenantExportContributor contributor();

    /** A new tenant with whatever the module needs (legal entity, people...). */
    protected UUID tenant(String slug) {
        return FIX.tenant(slug);
    }

    /** Seeds one row of {@code contributor().table()} in {@code tenant}, with every supplied column set. */
    protected abstract Seeded seed(UUID tenant);

    @Test
    void declaresOnlyColumnsThePlatformCannotExportItself() {
        TenantExportContributor c = contributor();
        String table = c.table();
        assertThat(table).as("schema.table").matches("^[a-z_]+\\.[a-z0-9_]+$");
        List<Map<String, Object>> t = ADMIN.queryForList(
                "select exportable, has_id from saas.tenant_data_tables() where table_name = ?", table);
        assertThat(t).as("%s is part of the tenant export", table).hasSize(1);
        assertThat(t.getFirst().get("exportable")).isEqualTo(true);
        assertThat(t.getFirst().get("has_id")).as("%s has an id column", table).isEqualTo(true);
        Set<String> columns = c.columns();
        assertThat(columns).isNotEmpty();
        // SAAS-P2C-01/02: a blind index or a column excluded by design is never supplied
        assertThat(columns).as("*_bidx columns are excluded by the platform").noneMatch(x -> x.endsWith("_bidx"));
        assertThat(columns).as("excluded columns are never supplied").doesNotContainAnyElementsOf(
                c.excludedColumns().keySet());
        for (String col : columns) {
            List<Boolean> exported = ADMIN.queryForList(
                    "select exported from saas.tenant_export_columns(?) where column_name = ?", Boolean.class, table,
                    col);
            assertThat(exported).as("%s.%s exists", table, col).hasSize(1);
            assertThat(exported.getFirst()).as("%s.%s is encrypted or pii:P3 (else the platform exports it)", table,
                    col).isFalse();
        }
    }

    @Test
    void suppliesTheClearValuesOfTheBoundTenantsAskedRowsOnly() throws Exception {
        UUID a = tenant("tec-a");
        UUID b = tenant("tec-b");
        Seeded rowA = seed(a);
        Seeded otherA = seed(a);
        Seeded rowB = seed(b);
        assertThat(rowA.clearValues().keySet()).as("seed sets every supplied column")
                .containsExactlyInAnyOrderElementsOf(contributor().columns());

        Map<UUID, Map<String, Object>> got = asExport(a, () -> contributor().values(a,
                List.of(rowA.rowId(), rowB.rowId())));
        assertThat(got).containsOnlyKeys(rowA.rowId());
        assertThat(got.get(rowA.rowId())).containsAllEntriesOf(rowA.clearValues());
        assertThat(got.get(rowA.rowId()).keySet()).isSubsetOf(contributor().columns());
        assertThat(got).doesNotContainKey(otherA.rowId());

        Map<UUID, Map<String, Object>> asB = asExport(b, () -> contributor().values(b, List.of(rowA.rowId())));
        assertThat(asB).as("a row of another tenant").isEmpty();
        assertThat(asExport(a, () -> contributor().values(a, List.of()))).isEmpty();
    }

    /** As the export worker calls a contributor: the tenant's context, no user, purpose tenant-export. */
    protected static <T> T asExport(UUID tenant, java.util.concurrent.Callable<T> op) throws Exception {
        return TenantContext.callWith(new TenantContext(tenant, null, "tenant-export", "tenant-export", null), op);
    }
}
