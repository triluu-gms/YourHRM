package vn.yourhrm.saas.internal.application.entitlement;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.OptionalLong;
import vn.yourhrm.saas.internal.application.ops.QuotaService;
import vn.yourhrm.shared.common.entitlement.TenantLimits;

/**
 * {@link TenantLimits} over the entitlement resolver: the limit as of today, tenant-wide. A fractional limit is
 * rounded down (a limit of 2.5 legal entities allows 2). {@code quota.*} keys are the operational quotas of
 * {@link QuotaService}.
 */
class SaasTenantLimits implements TenantLimits {

    private final EntitlementService entitlements;
    private final QuotaService quotas;

    SaasTenantLimits(EntitlementService entitlements, QuotaService quotas) {
        this.entitlements = entitlements;
        this.quotas = quotas;
    }

    @Override
    public OptionalLong limit(String key) {
        if (key.startsWith("quota.")) {
            return quotas.limit(key);    // operational quota (US-SAAS-075), not a plan limit
        }
        return entitlements.capabilities(null, null).limit(key)
                .map(v -> OptionalLong.of(v.setScale(0, RoundingMode.FLOOR).max(BigDecimal.ZERO).longValueExact()))
                .orElse(OptionalLong.empty());
    }
}
