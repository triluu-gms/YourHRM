package vn.yourhrm.payroll.internal.application;

import java.util.Map;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.saas.api.OnboardingSignals;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/** Payroll's part of the onboarding wizard (BR-SAAS-074): pay calendars of the tenant. */
@Component
class PayrollOnboardingSignals implements OnboardingSignals {

    private final PayDb db;

    PayrollOnboardingSignals(PayDb db) {
        this.db = db;
    }

    @Override
    @PayTransactional(readOnly = true)
    public Map<String, Long> counts() {
        return Map.of("pay.pay_calendars", db.jdbc().sql("select count(*) from pay.pay_calendar where tenant_id = :t")
                .param("t", TenantContext.current().tenantId()).query(Long.class).single());
    }
}
