package vn.yourhrm.shared.common.privacy;

import java.time.Period;
import java.util.Optional;

/**
 * The tenant's own retention periods from the SaaS retention register ({@code saas.retention_policy}, US-SAAS-039,
 * Core interface C-26), implemented by the SaaS module. Only the tenant's override rows are returned; the platform
 * defaults (sentinel tenant) are not, because each module takes the statutory floor from the Legal Parameter Service.
 * The caller decides what an override may do: under CORE-P2-26 an override may only lengthen retention beyond the
 * legal floor; a shorter one is ignored. Read in the bound tenant context. Without an implementation a module keeps
 * its floors.
 */
public interface RetentionPolicies {

    /**
     * The tenant's override for {@code dataCategory} (e.g. a document retention class such as {@code COMPANY_RECORDS}),
     * empty when the tenant set none.
     */
    Optional<TenantPeriod> tenantOverride(String dataCategory);

    /** {@code period} as stored (years / months / days); {@code anchorEvent} and {@code action} as in the register. */
    record TenantPeriod(String dataCategory, Period period, String anchorEvent, String action) {

        /** Whole months, a part month counted as a full one (retention is never shortened by rounding). */
        public long totalMonthsRoundedUp() {
            return period.toTotalMonths() + (period.getDays() > 0 ? 1 : 0);
        }
    }
}
