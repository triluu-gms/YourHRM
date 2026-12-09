package vn.yourhrm.payroll.internal.application.pit;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.domain.calc.PayrollLegalKeys;
import vn.yourhrm.payroll.internal.domain.pit.FinalisationEligibility;
import vn.yourhrm.payroll.internal.domain.pit.FinalisationEligibility.Facts;
import vn.yourhrm.payroll.internal.domain.pit.FinalisationEligibility.Result;
import vn.yourhrm.payroll.internal.application.run.PayAccess;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.pit.FinalisationAuthStore;
import vn.yourhrm.payroll.internal.infra.pit.FinalisationAuthStore.Auth;
import vn.yourhrm.payroll.internal.infra.pit.FinalisationAuthStore.Subject;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.legal.LegalParameters;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * PIT finalisation eligibility and authorisation (BR-PAY-058, BR-PAY-104, US-PAY-079; Payroll owns them, People only
 * shows the status). C&amp;B evaluates a legal entity's employments of a tax year ({@code pay.pit.update}); an employee
 * sees their own eligibility with its reasons and authorises (or declines) on ESS ({@code pay.pit.self}, SELF scope,
 * step-up), or C&amp;B records a paper authorisation. The eligibility is re-evaluated at every step as of the day it is
 * made; an employee who is no longer eligible is marked NOT_ELIGIBLE with the reasons. Once the 05/QTT-TNCN of the
 * legal entity and year is approved the authorisations are frozen.
 */
@Service
public class FinalisationAuthService {

    public static final String AUTHORISE = "AUTHORISE";
    public static final String DECLINE = "DECLINE";

    /**
     * @param decision    AUTHORISE | DECLINE
     * @param otherIncome the employee's declaration of other income of the year (required to authorise):
     *                    NONE | CASUAL_WITHHELD_WITHIN_LIMIT | OTHER
     */
    public record DecisionRequest(UUID employmentId, Integer taxYear, String decision, String otherIncome) {
    }

    public record OverrideRequest(boolean override, String note) {
    }

    public record AuthView(UUID id, UUID employmentId, String employeeNo, String fullName, UUID legalEntityId,
            int taxYear, boolean eligible, List<String> reasons, LocalDate asOf, String otherIncomeDeclaration,
            boolean override, String overrideNote, String status, Instant signedAt, String signedVia, int version) {
    }

    public record Evaluation(UUID legalEntityId, int taxYear, LocalDate asOf, boolean frozen, int evaluated,
            int eligible, int notEligible, Map<String, Integer> byStatus) {
    }

    private final FinalisationAuthStore store;
    private final AuthorizationService authz;
    private final ObjectProvider<LegalParameters> legal;
    private final BusinessClock clock;
    private final PayAccess access;

    FinalisationAuthService(FinalisationAuthStore store, AuthorizationService authz,
            ObjectProvider<LegalParameters> legal, BusinessClock clock, PayAccess access) {
        this.access = access;
        this.store = store;
        this.authz = authz;
        this.legal = legal;
        this.clock = clock;
    }

    /** Evaluates every employment of the legal entity in the tax year as of {@code asOf} (default today). */
    @PayTransactional
    public Evaluation evaluate(UUID legalEntityId, Integer taxYear, LocalDate asOf) {
        if (legalEntityId == null || taxYear == null) {
            throw ApiException.unprocessable("finalisation-scope-required", "The legal entity and tax year are required");
        }
        if (!authz.can(PayrollPermissions.PIT_UPDATE, new AuthorizationTarget.LegalEntity(legalEntityId))) {
            throw ApiException.notFound("legal entity", legalEntityId);
        }
        int year = taxYear;
        LocalDate day = asOf == null ? clock.today() : asOf;
        if (store.frozen(legalEntityId, year)) {
            return summary(legalEntityId, year, day, true, 0);
        }
        int minMonths = minContractMonths(legalEntityId, year);
        List<Subject> subjects = store.subjects(legalEntityId, year);
        for (Subject s : subjects) {
            refresh(s, year, day, minMonths, store.find(s.employmentId(), year, true), null);
        }
        return summary(legalEntityId, year, day, false, subjects.size());
    }

    @PayTransactional(readOnly = true)
    public List<AuthView> list(UUID legalEntityId, int taxYear, String status) {
        if (!authz.can(PayrollPermissions.PIT_VIEW, new AuthorizationTarget.LegalEntity(legalEntityId))) {
            throw ApiException.notFound("legal entity", legalEntityId);
        }
        String st = status == null || status.isBlank() ? null : status.strip().toUpperCase(Locale.ROOT);
        return access.visible(store.list(legalEntityId, taxYear, st), Auth::employmentId,
                a -> PayAccess.Window.year(taxYear)).stream().map(FinalisationAuthService::view).toList();
    }

    /** ESS: the employee's own eligibility of the tax year, evaluated today. */
    @PayTransactional
    public AuthView mine(UUID employmentId, Integer taxYear) {
        int year = year(taxYear);
        Subject s = subject(employmentId, year, PayrollPermissions.PIT_SELF);
        Optional<Auth> current = store.find(employmentId, year, true);
        if (store.frozen(s.legalEntityId(), year)) {
            return current.map(FinalisationAuthService::view)
                    .orElseThrow(() -> ApiException.notFound("finalisation authorisation", employmentId));
        }
        return view(refresh(s, year, clock.today(), minContractMonths(s.legalEntityId(), year), current, null));
    }

    /**
     * Authorises or declines, by the employee on ESS ({@code ess}) or recorded by C&amp;B.
     *
     * @param stepUpEvidence the server-verified step-up evidence of the ESS request ({@code EssStepUp}); required to
     *                       authorise on ESS, ignored for C&amp;B (a paper authorisation has none). Never a client value.
     */
    @PayTransactional
    public AuthView decide(DecisionRequest r, boolean ess, String stepUpEvidence) {
        int year = year(r.taxYear());
        String decision = r.decision() == null ? "" : r.decision().strip().toUpperCase(Locale.ROOT);
        if (!AUTHORISE.equals(decision) && !DECLINE.equals(decision)) {
            throw ApiException.unprocessable("invalid-decision", "The decision is AUTHORISE or DECLINE");
        }
        String declaration = r.otherIncome() == null ? null : r.otherIncome().strip().toUpperCase(Locale.ROOT);
        if (AUTHORISE.equals(decision) && (declaration == null
                || !FinalisationEligibility.DECLARATIONS.contains(declaration))) {
            throw ApiException.unprocessable("other-income-declaration-required",
                    "Declare the other income of the year: NONE, CASUAL_WITHHELD_WITHIN_LIMIT or OTHER");
        }
        if (ess && AUTHORISE.equals(decision) && (stepUpEvidence == null || stepUpEvidence.isBlank())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "step-up-required",
                    "Authorising needs a step-up authentication", Map.of());
        }
        Subject s = subject(r.employmentId(), year, ess ? PayrollPermissions.PIT_SUBMIT_SELF : null);
        requireOpen(s.legalEntityId(), year);
        LocalDate today = clock.today();
        Auth a = refresh(s, year, today, minContractMonths(s.legalEntityId(), year),
                store.find(s.employmentId(), year, true), AUTHORISE.equals(decision) ? declaration : null);
        String via = ess ? "ESS" : "ADMIN";
        if (AUTHORISE.equals(decision)) {
            if (!a.eligible()) {
                return view(a); // NOT_ELIGIBLE with the reasons; the declaration is kept
            }
            a = new Auth(a.id(), a.employmentId(), a.personId(), a.legalEntityId(), year, true, null, today,
                    a.evaluatedAt(), declaration, a.override(), a.overrideNote(), "AUTHORISED", clock.now(), via,
                    ess ? stepUpEvidence : null, a.employeeNo(), a.fullName(), a.version());
        } else {
            if (!a.eligible()) {
                throw ApiException.conflict("finalisation-not-eligible",
                        "The employee is not eligible: " + a.reasons());
            }
            a = new Auth(a.id(), a.employmentId(), a.personId(), a.legalEntityId(), year, true, null, today,
                    a.evaluatedAt(), a.otherIncomeDeclaration(), a.override(), a.overrideNote(), "DECLINED",
                    clock.now(), via, null, a.employeeNo(), a.fullName(), a.version());
        }
        store.update(a);
        return view(store.find(a.id(), false).orElseThrow());
    }

    /** ESS: withdraws the employee's own authorisation of the tax year. */
    @PayTransactional
    public AuthView withdrawOwn(UUID employmentId, Integer taxYear) {
        int year = year(taxYear);
        subject(employmentId, year, PayrollPermissions.PIT_SUBMIT_SELF);
        Auth a = store.find(employmentId, year, true)
                .orElseThrow(() -> ApiException.notFound("finalisation authorisation", employmentId));
        return withdraw(a, "ESS");
    }

    /** C&amp;B: withdraws an authorisation (the employee's written withdrawal). */
    @PayTransactional
    public AuthView withdraw(UUID id) {
        Auth a = admin(id);
        return withdraw(a, "ADMIN");
    }

    /**
     * C&amp;B accepts (or stops accepting) the reasons the system cannot decide, {@code CONTRACT_UNKNOWN} and
     * {@code OTHER_EMPLOYER_IN_YEAR} (e.g. a transfer within the group, BR-PAY-063), with a note; then re-evaluates.
     */
    @PayTransactional
    public AuthView override(UUID id, OverrideRequest r) {
        Auth a = admin(id);
        requireOpen(a.legalEntityId(), a.taxYear());
        String note = r.note() == null || r.note().isBlank() ? null : r.note().strip();
        if (r.override() && note == null) {
            throw ApiException.unprocessable("override-note-required", "Give the reason of the override");
        }
        Subject s = store.subject(a.employmentId(), a.taxYear())
                .orElseThrow(() -> ApiException.notFound("employment", a.employmentId()));
        Auth changed = new Auth(a.id(), a.employmentId(), a.personId(), a.legalEntityId(), a.taxYear(), a.eligible(),
                a.reasons(), a.asOf(), a.evaluatedAt(), a.otherIncomeDeclaration(), r.override(),
                r.override() ? note : null, a.status(), a.signedAt(), a.signedVia(), a.stepUpRef(), a.employeeNo(),
                a.fullName(), a.version());
        return view(refresh(s, a.taxYear(), clock.today(), minContractMonths(a.legalEntityId(), a.taxYear()),
                Optional.of(changed), null));
    }

    // ---------------------------------------------------------------------------------------------------- helpers

    private AuthView withdraw(Auth a, String via) {
        requireOpen(a.legalEntityId(), a.taxYear());
        if (!"AUTHORISED".equals(a.status())) {
            throw ApiException.conflict("finalisation-not-authorised", "Only an AUTHORISED finalisation can be withdrawn");
        }
        store.update(new Auth(a.id(), a.employmentId(), a.personId(), a.legalEntityId(), a.taxYear(), a.eligible(),
                a.reasons(), a.asOf(), a.evaluatedAt(), a.otherIncomeDeclaration(), a.override(), a.overrideNote(),
                "WITHDRAWN", clock.now(), via, null, a.employeeNo(), a.fullName(), a.version()));
        return view(store.find(a.id(), false).orElseThrow());
    }

    /**
     * Evaluates the employment and writes the row: a new row is PENDING or NOT_ELIGIBLE; a PENDING or AUTHORISED row
     * that is no longer eligible becomes NOT_ELIGIBLE (the employee authorises again once eligible); a NOT_ELIGIBLE row
     * that is eligible again becomes PENDING; DECLINED and WITHDRAWN keep their status. {@code declaration} replaces
     * the stored declaration when given.
     */
    private Auth refresh(Subject s, int year, LocalDate asOf, int minMonths, Optional<Auth> existing,
            String declaration) {
        String decl = declaration != null ? declaration : existing.map(Auth::otherIncomeDeclaration).orElse(null);
        boolean override = existing.map(Auth::override).orElse(false);
        Result res = FinalisationEligibility.evaluate(new Facts(s.taxResidency(), s.contractTypeCode(),
                s.contractStart(), s.contractEnd(), minMonths, s.status(), s.hireDate(), s.endDate(), asOf,
                s.otherEmployerInYear(), decl, override));
        if (existing.isEmpty()) {
            UUID id = store.insert(s, year, res.eligible(), res.reasonText(), asOf,
                    res.eligible() ? "PENDING" : "NOT_ELIGIBLE");
            if (declaration != null) {
                Auth fresh = store.find(id, true).orElseThrow();
                store.update(withDeclaration(fresh, declaration));
            }
            return store.find(id, true).orElseThrow();
        }
        Auth a = existing.get();
        String status = switch (a.status()) {
            case "PENDING", "AUTHORISED" -> res.eligible() ? a.status() : "NOT_ELIGIBLE";
            case "NOT_ELIGIBLE" -> res.eligible() ? "PENDING" : "NOT_ELIGIBLE";
            default -> a.status();
        };
        boolean unsigned = "NOT_ELIGIBLE".equals(status) && "AUTHORISED".equals(a.status());
        Auth next = new Auth(a.id(), a.employmentId(), a.personId(), a.legalEntityId(), a.taxYear(), res.eligible(),
                res.reasonText(), asOf, a.evaluatedAt(), decl, a.override(), a.overrideNote(), status,
                unsigned ? null : a.signedAt(), unsigned ? null : a.signedVia(), unsigned ? null : a.stepUpRef(),
                a.employeeNo(), a.fullName(), a.version());
        store.update(next);
        return store.find(a.id(), true).orElseThrow();
    }

    private static Auth withDeclaration(Auth a, String declaration) {
        return new Auth(a.id(), a.employmentId(), a.personId(), a.legalEntityId(), a.taxYear(), a.eligible(),
                a.reasons(), a.asOf(), a.evaluatedAt(), declaration, a.override(), a.overrideNote(), a.status(),
                a.signedAt(), a.signedVia(), a.stepUpRef(), a.employeeNo(), a.fullName(), a.version());
    }

    /**
     * The employment, visible on ESS with {@code selfPermission} (SELF scope: PIT_SELF to read, PIT_SUBMIT_SELF to
     * submit) or, when it is null, to C&amp;B on its legal entity; otherwise not found.
     */
    private Subject subject(UUID employmentId, int year, String selfPermission) {
        boolean ess = selfPermission != null;
        Subject s = employmentId == null ? null : store.subject(employmentId, year).orElse(null);
        if (s == null) {
            throw ApiException.notFound("employment", employmentId);
        }
        boolean ok = ess
                ? authz.can(selfPermission, new AuthorizationTarget.Employee(s.employmentId(),
                        s.legalEntityId(), s.orgUnitId(), null))
                : access.canEmployee(PayrollPermissions.PIT_UPDATE, s.legalEntityId(), s.employmentId(),
                        PayAccess.Window.year(year));
        if (!ok) {
            throw ApiException.notFound("employment", employmentId);
        }
        return s;
    }

    private Auth admin(UUID id) {
        Auth a = store.find(id, true).orElseThrow(() -> ApiException.notFound("finalisation authorisation", id));
        if (!access.canEmployee(PayrollPermissions.PIT_UPDATE, a.legalEntityId(), a.employmentId(),
                PayAccess.Window.year(a.taxYear()))) {
            throw ApiException.notFound("finalisation authorisation", id);
        }
        return a;
    }

    private void requireOpen(UUID legalEntityId, int year) {
        if (store.frozen(legalEntityId, year)) {
            throw ApiException.conflict("finalisation-frozen",
                    "The PIT finalisation of " + year + " is already approved; authorisations cannot change");
        }
    }

    private static int year(Integer taxYear) {
        if (taxYear == null) {
            throw ApiException.unprocessable("finalisation-tax-year-required", "The tax year is required");
        }
        return taxYear;
    }

    /** {@code PIT.FINALISATION.MIN_CONTRACT_MONTHS}, else {@code PIT.CASUAL.MIN_CONTRACT_MONTHS}, at year end. */
    private int minContractMonths(UUID legalEntityId, int year) {
        LegalParameters lp = legal.getIfAvailable();
        if (lp == null) {
            throw ApiException.unprocessable("legal-parameter-missing", "No legal parameter service");
        }
        LocalDate asOf = LocalDate.of(year, 12, 31);
        LegalParameters.Scope scope = new LegalParameters.Scope(legalEntityId, null);
        return lp.value(PayrollLegalKeys.PIT_FINALISATION_MIN_CONTRACT_MONTHS, scope, asOf)
                .or(() -> lp.value(PayrollLegalKeys.PIT_CASUAL_MIN_CONTRACT_MONTHS, scope, asOf))
                .map(v -> v.asDecimal().intValue())
                .orElseThrow(() -> ApiException.unprocessable("legal-parameter-missing",
                        PayrollLegalKeys.PIT_FINALISATION_MIN_CONTRACT_MONTHS + " is not defined on " + asOf));
    }

    private Evaluation summary(UUID le, int year, LocalDate asOf, boolean frozen, int evaluated) {
        List<Auth> all = store.list(le, year, null);
        Map<String, Integer> byStatus = new HashMap<>();
        int eligible = 0;
        for (Auth a : all) {
            byStatus.merge(a.status(), 1, Integer::sum);
            if (a.eligible()) {
                eligible++;
            }
        }
        return new Evaluation(le, year, asOf, frozen, evaluated, eligible, all.size() - eligible, byStatus);
    }

    static AuthView view(Auth a) {
        List<String> reasons = a.reasons() == null ? List.of() : Arrays.asList(a.reasons().split(","));
        return new AuthView(a.id(), a.employmentId(), a.employeeNo(), a.fullName(), a.legalEntityId(), a.taxYear(),
                a.eligible(), reasons, a.asOf(), a.otherIncomeDeclaration(), a.override(), a.overrideNote(),
                a.status(), a.signedAt(), a.signedVia(), a.version());
    }
}
