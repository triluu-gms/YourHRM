package vn.yourhrm.saas.api;

import java.util.Map;

/**
 * What a module tells the onboarding wizard (BR-SAAS-074) about the tenant's set-up: counts keyed
 * {@code <module>.<what>}, e.g. {@code core.org_units}, {@code ppl.employments}, {@code att.schedule_patterns},
 * {@code pay.pay_calendars}. Declared by SaaS, implemented by the owning modules (SaaS never reads their schemas).
 * Called in the tenant's {@code TenantContext}; read only; a module that is absent simply contributes nothing.
 */
public interface OnboardingSignals {

    Map<String, Long> counts();
}
