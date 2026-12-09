package vn.yourhrm.saas.internal.application.privacy;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.shared.common.privacy.ConsentChecks;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * {@link ConsentChecks} for every module ({@code hasConsent(subject, purpose, asOf)}, US-SAAS-041): reads
 * {@code saas.consent_record} on the SaaS pool in the caller's tenant. Never answers for another tenant than the
 * bound one; without a bound tenant (a job) it binds {@code tenantId} for the read only.
 */
@Component
class SaasConsentChecks implements ConsentChecks {

    private final ConsentService consents;

    SaasConsentChecks(ConsentService consents) {
        this.consents = consents;
    }

    @Override
    public boolean hasConsent(UUID tenantId, String subjectType, UUID subjectId, String purpose, Instant asOf) {
        Optional<TenantContext> ctx = TenantContext.optional();
        if (ctx.isPresent()) {
            return ctx.get().tenantId().equals(tenantId)
                    && consents.check(tenantId, subjectType, subjectId, purpose, asOf);
        }
        try {
            return TenantContext.callWith(new TenantContext(tenantId, null, null, "consent-check", null),
                    () -> consents.check(tenantId, subjectType, subjectId, purpose, asOf));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
