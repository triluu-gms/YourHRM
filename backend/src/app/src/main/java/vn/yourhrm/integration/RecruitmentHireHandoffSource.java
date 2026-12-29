package vn.yourhrm.integration;

import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.people.api.HireHandoffSource;
import vn.yourhrm.recruitment.api.HireHandoffs;
import vn.yourhrm.recruitment.api.HireHandoffs.HandoffPackage;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * P2C-INTEGRATE (Dev2 People): People's {@link HireHandoffSource} port over Recruitment's pull API
 * {@link HireHandoffs#pull} (D7, BRD 05 §7.3). It lives in the app module because People cannot depend on Recruitment
 * (Recruitment depends on People) and the P2C round does not edit Recruitment code; it may move into
 * {@code vn.yourhrm.recruitment} later. The pull runs under People's service identity (the tenant bound, no user):
 * People has already checked {@code hr.employment.create} on the hand-off's legal entity. Values stay in memory.
 */
@Component
class RecruitmentHireHandoffSource implements HireHandoffSource {

    private final HireHandoffs handoffs;

    RecruitmentHireHandoffSource(HireHandoffs handoffs) {
        this.handoffs = handoffs;
    }

    @Override
    public Optional<Package> pull(UUID hireId) {
        TenantContext caller = TenantContext.current();
        TenantContext service = new TenantContext(caller.tenantId(), null, null, caller.requestId(), caller.locale());
        try {
            return TenantContext.callWith(service, () -> handoffs.pull(hireId)).map(RecruitmentHireHandoffSource::map);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Recruitment hand-off pull failed", e);
        }
    }

    private static Package map(HandoffPackage p) {
        var person = p.person();
        var statutory = p.statutory();
        var c = p.compensation();
        return new Package(p.hireId(), person == null ? null : person.email(), person == null ? null : person.phone(),
                person == null ? null : person.idDocType(), person == null ? null : person.idDocNumber(),
                statutory == null ? null : statutory.taxCode(), statutory == null ? null : statutory.siNumber(),
                c == null ? null : new Compensation(c.salaryBasis(), c.baseSalaryAmount(), c.agreedNetAmount(),
                        c.currencyCode(), c.probationPct(), c.effectiveDate()));
    }
}
