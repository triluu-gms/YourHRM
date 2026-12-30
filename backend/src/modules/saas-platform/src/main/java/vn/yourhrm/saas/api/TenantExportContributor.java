package vn.yourhrm.saas.api;

import java.util.Collection;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * SPI of the full tenant export at offboarding (BR-SAAS-018, D-dev2-02): the module that owns a table supplies the
 * clear values of the columns the platform cannot read (ciphertext {@code *_enc}, columns classified {@code pii:P3}:
 * national id, tax code, bank account...). The export is itself encrypted with the owner's passphrase, so the tenant
 * (the controller) gets back all of its data. Found as Spring beans; SaaS depends on no module.
 *
 * <p>The export reads the table in pages of rows (by {@code id}) and calls {@link #values} once per page, in the
 * tenant's {@code TenantContext} (no user); the contributor opens its own module transaction and decrypts with its
 * own keys. The value of a column is written under that column's own name in the row's JSON line, in clear. A column
 * no contributor covers stays omitted and is listed in the manifest ({@code omittedColumns}); BR-SAAS-018 is complete
 * only when no such column is omitted. Columns excluded by design ({@link TenantExportExclusion}: blind indexes,
 * secrets, staging) are listed apart ({@code excludedColumns}) and do not count as omitted (SAAS-P2C-01/02). Values
 * never reach logs, events or exceptions.
 */
public interface TenantExportContributor {

    /**
     * Columns of {@link #table()} (bare database names) left out of the export by design, with the closed reason
     * (SAAS-P2C-02): a secret is never supplied, whatever its type. {@code *_bidx} columns are excluded by the
     * platform without declaration. Tables without a column to decrypt declare through {@link TenantExportExclusions}.
     */
    default Map<String, TenantExportExclusion> excludedColumns() {
        return Map.of();
    }

    /** The table, {@code schema.table}, e.g. {@code hr.person}; it must have an {@code id} column. */
    String table();

    /** The columns of {@link #table()} this contributor supplies in clear (database column names). */
    Set<String> columns();

    /**
     * The clear values of {@link #columns()} for the given rows of the bound tenant: row id → (column → value; null
     * or absent when the row has none). Rows of another tenant are never returned.
     */
    Map<UUID, Map<String, Object>> values(UUID tenantId, Collection<UUID> rowIds);
}
