package vn.yourhrm.saas.api;

import java.util.Map;

/**
 * SPI of the columns a module leaves out of the full tenant export by design (SAAS-P2C-01/02), for tables where it has
 * no column to decrypt (otherwise {@link TenantExportContributor#excludedColumns()} does the same). Found as Spring
 * beans; a module declares only columns of its own schema ({@code TenantExportCoverage} reports
 * {@code TABLE_OF_ANOTHER_MODULE}, {@code UNKNOWN_TABLE}, {@code UNKNOWN_COLUMN}, {@code EXCLUDED_AND_SUPPLIED}).
 * {@code *_bidx} columns are excluded by the platform and need no declaration.
 */
public interface TenantExportExclusions {

    /** {@code schema.table.column} → reason, e.g. {@code rec.portal_signing_key.wrapped_key → SECURITY_SECRET}. */
    Map<String, TenantExportExclusion> excludedColumns();
}
