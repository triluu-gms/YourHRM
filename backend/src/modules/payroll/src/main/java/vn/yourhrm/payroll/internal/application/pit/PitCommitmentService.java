package vn.yourhrm.payroll.internal.application.pit;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.domain.calc.PayrollLegalKeys;
import vn.yourhrm.payroll.internal.domain.pit.TaxCodes;
import vn.yourhrm.payroll.internal.application.run.PayAccess;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore.ProfileRow;
import vn.yourhrm.payroll.internal.infra.pit.CasualStore;
import vn.yourhrm.payroll.internal.infra.pit.CasualStore.Commitment;
import vn.yourhrm.payroll.internal.infra.pit.PitStore;
import vn.yourhrm.people.api.StatutoryIdentities;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.legal.LegalParameters;

/**
 * 08/CK-TNCN commitments (BR-PAY-055, US-PAY-076; Payroll owns them, People only shows the status). An employee
 * submits one on ESS ({@code pay.pit.self} with SELF scope) or C&amp;B enters it ({@code pay.pit.update} on the legal
 * entity); a casual payee's is always entered by C&amp;B. Checks: the payee has a valid tax code, the estimated
 * income of the year is within the annual threshold (12 x the monthly self deduction of the tax year, or the legal
 * parameter {@code PIT.COMMITMENT.MAX_ANNUAL_INCOME} when the pack defines it, {@code [verify-legal]}), one VALID
 * commitment per payee and year. When the payee's income of the year passes the threshold the commitment becomes
 * EXCEEDED and withholding resumes (casual payments: at once; employees: from the next run).
 */
@Service
public class PitCommitmentService {

    static final String MAX_ANNUAL_INCOME = "PIT.COMMITMENT.MAX_ANNUAL_INCOME";

    public record CommitmentRequest(String payeeKind, UUID employmentId, UUID casualPayeeId, Integer taxYear,
            BigDecimal estimatedIncome) {
    }

    public record CommitmentView(UUID id, String payeeKind, UUID employmentId, UUID casualPayeeId, int taxYear,
            BigDecimal estimatedIncome, boolean hasTaxCode, String status, String submittedVia,
            Instant submittedAt, Instant exceededAt, int version) {
    }

    private final CasualStore store;
    private final PitStore pit;
    private final ProjectionStore projections;
    private final AuthorizationService authz;
    private final ObjectProvider<LegalParameters> legal;
    private final ObjectProvider<StatutoryIdentities> identities;
    private final PayAccess access;

    PitCommitmentService(CasualStore store, PitStore pit, ProjectionStore projections, AuthorizationService authz,
            ObjectProvider<LegalParameters> legal, ObjectProvider<StatutoryIdentities> identities,
            PayAccess access) {
        this.access = access;
        this.store = store;
        this.pit = pit;
        this.projections = projections;
        this.authz = authz;
        this.legal = legal;
        this.identities = identities;
    }

    /** A commitment recorded by C&amp;B (no step-up evidence). Transactional itself: a self-call skips the proxy. */
    @PayTransactional
    public CommitmentView submit(CommitmentRequest r) {
        return submit(r, null);
    }

    /**
     * @param stepUpEvidence server-verified step-up evidence of an ESS submission ({@code EssStepUp}), or {@code null};
     *                       kept only when the employee submits on ESS. Never a client value.
     */
    @PayTransactional
    public CommitmentView submit(CommitmentRequest r, String stepUpEvidence) {
        String kind = r.payeeKind() == null ? (r.casualPayeeId() != null ? "CASUAL" : "EMPLOYEE")
                : r.payeeKind().strip().toUpperCase(java.util.Locale.ROOT);
        if (r.taxYear() == null) {
            throw ApiException.unprocessable("commitment-tax-year-required", "The tax year is required");
        }
        int year = r.taxYear();
        if (r.estimatedIncome() == null || r.estimatedIncome().signum() < 0) {
            throw ApiException.unprocessable("commitment-estimate-required",
                    "The estimated income of the year is required and not negative");
        }
        String via;
        UUID legalEntity;
        boolean taxCode;
        UUID employment = null;
        UUID payee = null;
        if ("EMPLOYEE".equals(kind)) {
            employment = r.employmentId();
            ProfileRow p = employment == null ? null : projections.profile(employment).orElse(null);
            if (p == null) {
                throw ApiException.notFound("employment", r.employmentId());
            }
            legalEntity = p.legalEntityId();
            if (access.canEmployee(PayrollPermissions.PIT_UPDATE, legalEntity, employment,
                    PayAccess.Window.year(year))) {
                via = "ADMIN";
            } else if (authz.can(PayrollPermissions.PIT_SUBMIT_SELF, new AuthorizationTarget.Employee(employment,
                    legalEntity, p.orgUnitId(), null))) {
                via = "ESS";
            } else {
                throw ApiException.notFound("employment", employment);
            }
            StatutoryIdentities ids = identities.getIfAvailable();
            var who = ids == null ? Map.<UUID, StatutoryIdentities.Identity>of()
                    : ids.identities(List.of(p.personId()), "pay.PIT_COMMITMENT", legalEntity);
            taxCode = Optional.ofNullable(who.get(p.personId())).map(StatutoryIdentities.Identity::taxCode)
                    .map(TaxCodes::valid).orElse(false);
        } else if ("CASUAL".equals(kind)) {
            payee = r.casualPayeeId();
            if (!authz.can(PayrollPermissions.PIT_UPDATE, AuthorizationTarget.tenant())) {
                throw ApiException.notFound("casual payee", payee);
            }
            CasualStore.Payee cp = payee == null ? null : store.payee(payee).orElse(null);
            if (cp == null) {
                throw ApiException.notFound("casual payee", r.casualPayeeId());
            }
            if ("NON_RESIDENT".equals(cp.residency())) {
                throw ApiException.unprocessable("commitment-non-resident",
                        "A non-resident cannot commit to no withholding (BR-PAY-054)");
            }
            via = "ADMIN";
            legalEntity = null;
            taxCode = cp.taxCodeEnc() != null;
        } else {
            throw ApiException.unprocessable("invalid-payee-kind", "The payee kind is EMPLOYEE or CASUAL");
        }
        if (!taxCode) {
            throw ApiException.unprocessable("commitment-tax-code-required",
                    "A 08/CK-TNCN commitment needs a valid personal tax code on file (BR-PAY-055)");
        }
        BigDecimal threshold = threshold(legalEntity, year);
        if (r.estimatedIncome().compareTo(threshold) > 0) {
            throw ApiException.unprocessable("commitment-estimate-above-threshold",
                    "The estimated income of the year is above the threshold of " + threshold.toPlainString());
        }
        if (store.validCommitment(employment, payee, year).isPresent()) {
            throw ApiException.conflict("commitment-exists", "A valid commitment of " + year + " is already on file");
        }
        UUID id = Ids.newId();
        store.insertCommitment(new Commitment(id, kind, employment, payee, year, r.estimatedIncome(), true, "VALID",
                via, null, "ESS".equals(via) ? stepUpEvidence : null, null, 0));
        return view(store.commitment(id).orElseThrow());
    }

    @PayTransactional
    public CommitmentView revoke(UUID id) {
        Commitment c = visible(id, true);
        if (!"VALID".equals(c.status())) {
            throw ApiException.conflict("commitment-not-valid", "Only a VALID commitment can be revoked");
        }
        store.setCommitmentStatus(id, "REVOKED", false);
        return view(store.commitment(id).orElseThrow());
    }

    @PayTransactional(readOnly = true)
    public List<CommitmentView> list(UUID employmentId, UUID casualPayeeId, Integer taxYear) {
        if (employmentId != null) {
            ProfileRow p = projections.profile(employmentId)
                    .orElseThrow(() -> ApiException.notFound("employment", employmentId));
            if (!access.canEmployee(PayrollPermissions.PIT_VIEW, p.legalEntityId(), employmentId,
                    taxYear == null ? PayAccess.EVER : PayAccess.Window.year(taxYear))
                    && !authz.can(PayrollPermissions.PIT_SELF, new AuthorizationTarget.Employee(employmentId,
                            p.legalEntityId(), p.orgUnitId(), null))) {
                throw ApiException.notFound("employment", employmentId);
            }
        } else if (!authz.can(PayrollPermissions.PIT_VIEW, AuthorizationTarget.tenant())) {
            throw ApiException.notFound("commitments", casualPayeeId);
        }
        return store.commitments(employmentId, casualPayeeId, taxYear).stream().map(PitCommitmentService::view)
                .toList();
    }

    /**
     * The annual threshold: {@code PIT.COMMITMENT.MAX_ANNUAL_INCOME} when defined, else 12 x the monthly self
     * deduction at the end of the tax year.
     */
    public BigDecimal threshold(UUID legalEntityId, int taxYear) {
        LegalParameters lp = legal.getIfAvailable();
        LocalDate asOf = LocalDate.of(taxYear, 12, 31);
        LegalParameters.Scope scope = new LegalParameters.Scope(legalEntityId, null);
        if (lp == null) {
            throw ApiException.unprocessable("legal-parameter-missing", "No legal parameter service");
        }
        Optional<BigDecimal> explicit = lp.value(MAX_ANNUAL_INCOME, scope, asOf).map(LegalParameters.Value::asDecimal);
        if (explicit.isPresent()) {
            return explicit.get();
        }
        return lp.value(PayrollLegalKeys.PIT_DEDUCTION_SELF, scope, asOf).map(LegalParameters.Value::asDecimal)
                .map(v -> v.multiply(BigDecimal.valueOf(12)))
                .orElseThrow(() -> ApiException.unprocessable("legal-parameter-missing",
                        PayrollLegalKeys.PIT_DEDUCTION_SELF + " is not defined on " + asOf));
    }

    /**
     * After a run posts an employee's PIT: when the employment's taxable income of the year passes the threshold, its
     * VALID commitment becomes EXCEEDED (the next run withholds). Returns true when it changed.
     */
    @PayTransactional
    public boolean checkEmployee(UUID employmentId, UUID legalEntityId, int taxYear, BigDecimal pendingTaxable) {
        Optional<Commitment> c = store.validCommitment(employmentId, null, taxYear);
        if (c.isEmpty()) {
            return false;
        }
        ProfileRow p = projections.profile(employmentId).orElse(null);
        BigDecimal year = p == null ? BigDecimal.ZERO : pit.ofPersonYear(p.personId(), taxYear).stream()
                .filter(w -> w.employmentId().equals(employmentId)).map(PitStore.Withholding::taxable)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (year.add(pendingTaxable == null ? BigDecimal.ZERO : pendingTaxable)
                .compareTo(threshold(legalEntityId, taxYear)) > 0) {
            return store.setCommitmentStatus(c.get().id(), "EXCEEDED", true);
        }
        return false;
    }

    private Commitment visible(UUID id, boolean write) {
        Commitment c = store.commitment(id).orElseThrow(() -> ApiException.notFound("commitment", id));
        String perm = write ? PayrollPermissions.PIT_UPDATE : PayrollPermissions.PIT_VIEW;
        AuthorizationTarget target = AuthorizationTarget.tenant();
        if (c.employmentId() != null) {
            ProfileRow p = projections.profile(c.employmentId()).orElse(null);
            if (p != null) {
                target = new AuthorizationTarget.LegalEntity(p.legalEntityId());
                if (!authz.can(perm, target) && authz.can(write ? PayrollPermissions.PIT_SUBMIT_SELF
                        : PayrollPermissions.PIT_SELF,
                        new AuthorizationTarget.Employee(c.employmentId(), p.legalEntityId(), p.orgUnitId(), null))) {
                    return c;
                }
            }
        }
        if (!authz.can(perm, target)
                || !access.employmentVisible(c.employmentId(), PayAccess.Window.year(c.taxYear()))) {
            throw ApiException.notFound("commitment", id);
        }
        return c;
    }

    static CommitmentView view(Commitment c) {
        return new CommitmentView(c.id(), c.payeeKind(), c.employmentId(), c.casualPayeeId(), c.taxYear(),
                c.estimatedIncome(), c.hasTaxCode(), c.status(), c.submittedVia(), c.submittedAt(), c.exceededAt(),
                c.version());
    }
}
