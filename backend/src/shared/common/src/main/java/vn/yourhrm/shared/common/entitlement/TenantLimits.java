package vn.yourhrm.shared.common.entitlement;

import java.util.OptionalLong;

/**
 * Numeric plan limits of the bound tenant, resolved by SaaS from the subscription / entitlements
 * ({@code saas.entitlement}, {@code saas.plan_version.limits}; BR-SAAS-008, C-02). Implemented by the SaaS
 * module; modules only read. An empty result means "no limit is defined for this tenant".
 */
public interface TenantLimits {

    /** Maximum number of legal entities (DRAFT + ACTIVE) per tenant (BR-CORE-001, BR-SAAS-002). */
    String LEGAL_ENTITIES = "limit.legal_entities";

    /** Operational quota (US-SAAS-075, NFR-SAAS-005): jobs of the tenant running at once. */
    String QUOTA_CONCURRENT_JOBS = "quota.concurrent_jobs";

    /** Operational quota: report runs per hour. */
    String QUOTA_REPORT_RUNS_PER_HOUR = "quota.report_runs_per_hour";

    /** Operational quota: export files per hour. */
    String QUOTA_EXPORT_FILES_PER_HOUR = "quota.export_files_per_hour";

    /** Operational quota: system e-mails sent per minute. */
    String QUOTA_EMAILS_PER_MINUTE = "quota.emails_per_minute";

    /** The limit {@code key} for the tenant of the current {@code TenantContext}. */
    OptionalLong limit(String key);
}
