package vn.yourhrm.saas.internal.application.privacy;

import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.saas.internal.infra.SaasTransactional;
import vn.yourhrm.saas.internal.infra.privacy.ConsentStore;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.privacy.ConsentRegistry;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * {@link ConsentRegistry} for the modules (P2C, P2C-INTEGRATE: added by Recruitment Dev5 for the career-site and
 * candidate-portal consents, BR-REC-059 / BR-REC-024). Delegates to {@link ConsentService}, so the rules (purpose of
 * the subject type, notice version in effect, channel, ConsentChanged event) are the registry's own.
 */
@Component
class SaasConsentRegistry implements ConsentRegistry {

    private final ConsentService consents;
    private final ConsentStore store;
    private final BusinessClock clock;

    SaasConsentRegistry(ConsentService consents, ConsentStore store, BusinessClock clock) {
        this.consents = consents;
        this.store = store;
        this.clock = clock;
    }

    @Override
    @SaasTransactional(readOnly = true)
    public Optional<Notice> currentNotice(String purposeCode) {
        return store.currentNotice(TenantContext.current().tenantId(), purposeCode, clock.today())
                .map(n -> new Notice(n.purposeCode(), n.versionNo(), n.titleVi(), n.titleEn(), n.bodyVi(),
                        n.bodyEn(), n.validFrom()));
    }

    @Override
    public UUID give(String subjectType, UUID subjectId, String purposeCode, int noticeVersion, String channel) {
        return consents.give(subjectType, subjectId, purposeCode, noticeVersion, channel).id();
    }

    @Override
    public boolean withdraw(String subjectType, UUID subjectId, String purposeCode, String channel) {
        try {
            consents.withdraw(subjectType, subjectId, purposeCode, channel);
            return true;
        } catch (ApiException e) {
            if (e.status().value() == 404) {
                return false;
            }
            throw e;
        }
    }
}
