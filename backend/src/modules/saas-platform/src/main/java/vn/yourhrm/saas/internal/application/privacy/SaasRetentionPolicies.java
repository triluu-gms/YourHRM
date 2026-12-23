package vn.yourhrm.saas.internal.application.privacy;

import java.time.Period;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.saas.internal.infra.SaasTransactional;
import vn.yourhrm.saas.internal.infra.privacy.RetentionStore;
import vn.yourhrm.shared.common.privacy.RetentionPolicies;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * {@link RetentionPolicies} (C-26) over {@code saas.retention_policy}: the bound tenant's own row for a data category,
 * read on the SaaS pool under RLS. The platform default rows are not overrides and are never returned.
 */
@Component
class SaasRetentionPolicies implements RetentionPolicies {

    private final RetentionStore store;

    SaasRetentionPolicies(RetentionStore store) {
        this.store = store;
    }

    @Override
    @SaasTransactional(readOnly = true)
    public Optional<TenantPeriod> tenantOverride(String dataCategory) {
        UUID tenant = TenantContext.current().tenantId();
        return store.tenantOverride(tenant, dataCategory)
                .map(r -> new TenantPeriod(r.dataCategory(), Period.parse(r.retentionPeriod()), r.anchorEvent(),
                        r.action()));
    }
}
