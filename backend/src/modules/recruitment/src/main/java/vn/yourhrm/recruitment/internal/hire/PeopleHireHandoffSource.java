package vn.yourhrm.recruitment.internal.hire;

import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.people.api.HireHandoffSource;
import vn.yourhrm.recruitment.api.HireHandoffs;
import vn.yourhrm.recruitment.api.HireHandoffs.HandoffPackage;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Recruitment's implementation of People's {@link HireHandoffSource} port over its own pull API
 * {@link HireHandoffs#pull} (D7, BRD 05 §7.3, PPL-P2C-11): the provider of the package owns the adapter, so a change
 * of the pull package (e.g. the Bank group, PPL-P2C-13) touches one module. The pull runs under People's service
 * identity (the tenant bound, no user): People has already checked {@code hr.employment.create} on the hand-off's
 * legal entity. Values stay in memory: never log them (the account number included).
 */
@Component
class PeopleHireHandoffSource implements HireHandoffSource {

    private final HireHandoffs handoffs;

    PeopleHireHandoffSource(HireHandoffs handoffs) {
        this.handoffs = handoffs;
    }

    @Override
    public Optional<Package> pull(UUID hireId) {
        TenantContext caller = TenantContext.current();
        TenantContext service = new TenantContext(caller.tenantId(), null, null, caller.requestId(), caller.locale());
        try {
            return TenantContext.callWith(service, () -> handoffs.pull(hireId)).map(PeopleHireHandoffSource::map);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Recruitment hand-off pull failed", e);
        }
    }

    static Package map(HandoffPackage p) {
        var person = p.person();
        var statutory = p.statutory();
        var c = p.compensation();
        var b = p.bank();
        return new Package(p.hireId(), person == null ? null : person.email(), person == null ? null : person.phone(),
                person == null ? null : person.idDocType(), person == null ? null : person.idDocNumber(),
                statutory == null ? null : statutory.taxCode(), statutory == null ? null : statutory.siNumber(),
                c == null ? null : new Compensation(c.salaryBasis(), c.baseSalaryAmount(), c.agreedNetAmount(),
                        c.currencyCode(), c.probationPct(), c.effectiveDate()),
                b == null || b.accountNumber() == null ? null
                        : new Bank(b.bankCode(), b.branchName(), b.accountNumber(), b.holderName()));
    }
}
