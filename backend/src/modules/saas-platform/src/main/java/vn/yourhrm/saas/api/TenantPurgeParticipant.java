package vn.yourhrm.saas.api;

import java.util.UUID;

/**
 * SPI of a store outside the OLTP schemas that keeps tenant data and must be emptied by the tenant purge (P8 step 4,
 * BR-SAAS-019): the reporting store (BR-SAAS-047), a search index, a cache, an external archive. Found as Spring beans;
 * the purge calls every participant after the database rows are deleted and lists each result in the purge
 * certificate. Must be idempotent (a resumed purge calls it again) and touch only {@code tenantId}'s data.
 */
public interface TenantPurgeParticipant {

    /** Name shown in the certificate, e.g. {@code reporting-store}. */
    String store();

    /** Deletes everything of {@code tenantId}; returns the number of items deleted (rows, documents, keys). */
    long purge(UUID tenantId);
}
