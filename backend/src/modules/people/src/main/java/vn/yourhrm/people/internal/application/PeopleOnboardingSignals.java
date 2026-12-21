package vn.yourhrm.people.internal.application;

import java.util.Map;
import org.springframework.stereotype.Component;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.saas.api.OnboardingSignals;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/** People's part of the onboarding wizard (BR-SAAS-074): employments of the tenant (imported or entered). */
@Component
class PeopleOnboardingSignals implements OnboardingSignals {

    private final HrDb db;

    PeopleOnboardingSignals(HrDb db) {
        this.db = db;
    }

    @Override
    @HrTransactional(readOnly = true)
    public Map<String, Long> counts() {
        return Map.of("ppl.employments", db.jdbc().sql("select count(*) from hr.employment where tenant_id = :t")
                .param("t", TenantContext.current().tenantId()).query(Long.class).single());
    }
}
