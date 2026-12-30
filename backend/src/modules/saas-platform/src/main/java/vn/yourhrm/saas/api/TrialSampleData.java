package vn.yourhrm.saas.api;

import java.util.UUID;

/**
 * SPI of a module that seeds sample data into a new self-service trial tenant (BR-SAAS-004, PM D-dev1-16). SaaS calls
 * it in the background once the tenant is ready, inside the tenant's {@code TenantContext}; a failure never rolls the
 * tenant back. Every row written carries (or is traceable to) {@code batchId} so that {@link #remove} deletes exactly
 * the sample data when the Tenant Owner asks for it. Implementations are idempotent per batch.
 */
public interface TrialSampleData {

    /** Module code ({@code core}, {@code hr}, {@code att}, {@code pay}). */
    String module();

    void load(UUID tenantId, UUID batchId);

    void remove(UUID tenantId, UUID batchId);
}
