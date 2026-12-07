package vn.yourhrm.payroll.internal.application.pit;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.domain.pit.TaxCodes;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore.ProfileRow;
import vn.yourhrm.people.api.StatutoryIdentities;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Tax code check of a legal entity's employees (BR-PAY-061, US-PAY-074): every employment of the month whose personal
 * tax code (People, read as a sensitive read per person) is missing or fails {@link TaxCodes}. The list is the
 * exception list of the PIT filings; certificates are blocked for these employees (BR-PAY-059). Only codes and the
 * last four characters leave the service, never the tax code itself.
 */
@Service
public class TaxCodeCheckService {

    public record Problem(UUID employmentId, UUID personId, String employeeNo, String fullName, String code,
            String taxCodeLast4) {
    }

    public record Check(UUID legalEntityId, LocalDate month, int checked, List<Problem> problems) {
    }

    private final ProjectionStore projections;
    private final AuthorizationService authz;
    private final ObjectProvider<StatutoryIdentities> identities;

    TaxCodeCheckService(ProjectionStore projections, AuthorizationService authz,
            ObjectProvider<StatutoryIdentities> identities) {
        this.projections = projections;
        this.authz = authz;
        this.identities = identities;
    }

    @PayTransactional(readOnly = true)
    public Check check(UUID legalEntityId, LocalDate month) {
        if (!authz.can(PayrollPermissions.PIT_VIEW, new AuthorizationTarget.LegalEntity(legalEntityId))) {
            throw ApiException.notFound("legal entity", legalEntityId);
        }
        LocalDate m = month.withDayOfMonth(1);
        List<ProfileRow> profiles = projections.profilesOf(legalEntityId, m, m.plusMonths(1).minusDays(1));
        Map<UUID, StatutoryIdentities.Identity> who = taxCodes(profiles.stream().map(ProfileRow::personId).toList(),
                legalEntityId);
        List<Problem> problems = new ArrayList<>();
        for (ProfileRow p : profiles) {
            StatutoryIdentities.Identity i = who.get(p.personId());
            String code = i == null ? null : i.taxCode();
            TaxCodes.problem(code).ifPresent(x -> problems.add(new Problem(p.employmentId(), p.personId(),
                    p.employeeNo(), p.fullName(), x, last4(code))));
        }
        return new Check(legalEntityId, m, profiles.size(), problems);
    }

    /** The tax code problem of one person, empty when valid (certificates, commitments). */
    public java.util.Optional<String> problem(UUID personId, UUID legalEntityId) {
        StatutoryIdentities.Identity i = taxCodes(List.of(personId), legalEntityId).get(personId);
        return TaxCodes.problem(i == null ? null : i.taxCode());
    }

    private Map<UUID, StatutoryIdentities.Identity> taxCodes(List<UUID> persons, UUID legalEntityId) {
        StatutoryIdentities ids = identities.getIfAvailable();
        return ids == null || persons.isEmpty() ? Map.of()
                : ids.identities(persons, "pay.PIT_TAX_CODE_CHECK", legalEntityId);
    }

    private static String last4(String code) {
        String n = TaxCodes.normalise(code);
        return n == null || n.isEmpty() ? null : n.length() <= 4 ? n : n.substring(n.length() - 4);
    }
}
