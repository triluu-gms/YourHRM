package vn.yourhrm.core.internal.application;

import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import vn.yourhrm.saas.api.OnboardingSignals;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/** Core's part of the onboarding wizard (BR-SAAS-074): legal entities, org units, user accounts of the tenant. */
@Component
class CoreOnboardingSignals implements OnboardingSignals {

    private final JdbcClient jdbc;

    CoreOnboardingSignals(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional(readOnly = true)
    public Map<String, Long> counts() {
        UUID t = TenantContext.current().tenantId();
        return Map.of(
                "core.legal_entities", count("select count(*) from core.legal_entity where tenant_id = :t and status = 'ACTIVE'", t),
                "core.org_units", count("select count(*) from core.org_unit where tenant_id = :t", t),
                "core.users", count("select count(*) from core.user_account where tenant_id = :t and status <> 'DEACTIVATED'", t));
    }

    private long count(String sql, UUID t) {
        return jdbc.sql(sql).param("t", t).query(Long.class).single();
    }
}
