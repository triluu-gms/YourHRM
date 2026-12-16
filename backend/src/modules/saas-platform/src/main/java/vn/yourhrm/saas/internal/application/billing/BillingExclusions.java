package vn.yourhrm.saas.internal.application.billing;

import java.util.UUID;

/**
 * Tenants that never produce billing data (D-dev2-20, BR-SAAS-031: a sandbox is not billed). Asked at every point that
 * creates billable data: the {@code saas.BillableHeadcount} consumer, the usage reports, the period-end invoice run and
 * the add-on metering. The default bean ({@link NoBillingExclusions}) excludes nobody; the sandbox slice provides the
 * real one ({@code SandboxBillingExclusions}, reading {@code saas.tenant}) without this code referring to its column.
 */
public interface BillingExclusions {

    boolean excluded(UUID tenantId);
}
