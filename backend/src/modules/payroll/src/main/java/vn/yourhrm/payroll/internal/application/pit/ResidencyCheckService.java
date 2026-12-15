package vn.yourhrm.payroll.internal.application.pit;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.api.PayrollResidencyJobs;
import vn.yourhrm.payroll.internal.domain.calc.PayrollLegalKeys;
import vn.yourhrm.payroll.internal.domain.pit.ResidencyDays;
import vn.yourhrm.payroll.internal.application.run.PayAccess;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore;
import vn.yourhrm.payroll.internal.infra.pit.ResidencyStore;
import vn.yourhrm.payroll.internal.infra.pit.ResidencyStore.Check;
import vn.yourhrm.payroll.internal.infra.pit.ResidencyStore.Subject;
import vn.yourhrm.people.api.PersonResidencyProposals;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.EntitlementCheck;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.legal.LegalParameters;

/**
 * The 183-day residency check (BR-PAY-065, US-PAY-077). For each employment of a legal entity whose person has stays
 * in Vietnam on file (or is non-resident in People), it counts the days present in the calendar year and, in the year of
 * the first arrival, in the 12 months from it ({@link ResidencyDays}), and compares the result with People's status. A
 * difference is OPEN; C&amp;B sends it to People as a proposal (IN-32, {@link PersonResidencyProposals}) or dismisses it.
 * Payroll never changes the residency: HR approves the proposal in People, whose {@code PersonalDataChanged} updates
 * Payroll's projection, and the next check marks the sent row ACCEPTED.
 *
 * <p>Row life: an OPEN / NO_ACTION row is recomputed in place; a SENT, ACCEPTED or DISMISSED row is kept, and a
 * different computed status starts a new row.
 */
@Service
public class ResidencyCheckService implements PayrollResidencyJobs {

    private static final Logger log = LoggerFactory.getLogger(ResidencyCheckService.class);

    private static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");

    public record CheckView(UUID id, UUID employmentId, UUID personId, String employeeNo, String fullName,
            int taxYear, LocalDate asOf, int daysInCalendarYear, LocalDate windowStart, Integer daysInWindow,
            String computedResidency, String computedBasis, String peopleResidency, boolean mismatch, String status,
            UUID peopleProposalId, java.time.Instant sentAt, int version) {
    }

    public record RunResult(UUID legalEntityId, int taxYear, LocalDate asOf, int checked, int flagged,
            List<CheckView> checks) {
    }

    private final ResidencyStore store;
    private final ProjectionStore projections;
    private final AuthorizationService authz;
    private final ObjectProvider<LegalParameters> legal;
    private final ObjectProvider<PersonResidencyProposals> proposals;
    private final TransactionTemplate tx;
    private final PayAccess access;
    private final EntitlementCheck entitlement;

    ResidencyCheckService(ResidencyStore store, ProjectionStore projections, AuthorizationService authz,
            ObjectProvider<LegalParameters> legal, ObjectProvider<PersonResidencyProposals> proposals,
            @Qualifier(PayDb.TX) PlatformTransactionManager payTransactionManager, PayAccess access,
            EntitlementCheck entitlement) {
        this.access = access;
        this.entitlement = entitlement;
        this.store = store;
        this.projections = projections;
        this.authz = authz;
        this.legal = legal;
        this.proposals = proposals;
        this.tx = new TransactionTemplate(payTransactionManager);
    }

    /** On-demand check of a legal entity ({@code pay.pit.update} on it). */
    @PayTransactional
    public RunResult run(UUID legalEntityId, Integer taxYear, LocalDate asOf) {
        require(PayrollPermissions.PIT_UPDATE, legalEntityId);
        LocalDate day = asOf == null ? LocalDate.now(VN) : asOf;
        int year = taxYear == null ? day.getYear() : taxYear;
        if (day.isBefore(LocalDate.of(year, 1, 1))) {
            throw ApiException.unprocessable("invalid-as-of", "The as-of date is before the tax year " + year);
        }
        List<CheckView> out = compute(legalEntityId, year, day);
        return new RunResult(legalEntityId, year, day, out.size(),
                (int) out.stream().filter(v -> "OPEN".equals(v.status())).count(),
                access.visible(out, CheckView::employmentId, v -> PayAccess.Window.year(year)));
    }

    /**
     * The scheduler's monthly run: every legal entity where payroll is entitled today (BR-SAAS-010: an ended
     * subscription gets no new work), the tax year of {@code asOf}; no user scope.
     */
    @Override
    public Summary runMonthly(LocalDate asOf) {
        List<UUID> all = tx.execute(s -> store.legalEntities());
        List<UUID> les = all == null ? List.of()
                : all.stream().filter(le -> entitlement.isEnabled("module.pay", le)).toList();
        if (all != null && les.size() < all.size()) {
            log.info("Residency check as of {}: {} legal entities skipped, payroll not entitled", asOf,
                    all.size() - les.size());
        }
        int checked = 0;
        int flagged = 0;
        List<UUID> failed = new ArrayList<>();
        for (UUID le : les == null ? List.<UUID>of() : les) {
            try {
                List<CheckView> out = tx.execute(s -> compute(le, asOf.getYear(), asOf));
                checked += out.size();
                flagged += (int) out.stream().filter(v -> "OPEN".equals(v.status())).count();
            } catch (RuntimeException e) {
                // one legal entity (e.g. its LPS value is missing) never stops the others
                log.warn("Residency check of legal entity {} as of {} failed: {}", le, asOf, e.toString());
                failed.add(le);
            }
        }
        return new Summary(asOf, les == null ? 0 : les.size(), checked, flagged, List.copyOf(failed));
    }

    @PayTransactional(readOnly = true)
    public List<CheckView> list(UUID legalEntityId, int taxYear) {
        require(PayrollPermissions.PIT_VIEW, legalEntityId);
        Map<UUID, Subject> who = subjects(legalEntityId, taxYear);
        return access.visible(store.current(legalEntityId, taxYear), Check::employmentId,
                c -> PayAccess.Window.year(taxYear)).stream().map(c -> view(c, who.get(c.employmentId()))).toList();
    }

    /** Sends an OPEN check to People as a residency proposal (idempotent there on the check id). */
    @PayTransactional
    public CheckView send(UUID id) {
        Check c = writable(id);
        if (!"OPEN".equals(c.status())) {
            throw ApiException.conflict("residency-check-not-open", "Only an OPEN check can be sent to People");
        }
        PersonResidencyProposals people = proposals.getIfAvailable();
        if (people == null) {
            throw ApiException.unprocessable("people-unavailable", "People's residency intake is not available");
        }
        boolean window = "MONTHS_12".equals(c.computedBasis());
        int days = window && c.daysInWindow() != null ? c.daysInWindow() : c.daysInCalendarYear();
        LocalDate from = window ? c.windowStart() : LocalDate.of(c.taxYear(), 1, 1);
        UUID proposal = people.receive(new PersonResidencyProposals.Proposal(c.personId(), c.id().toString(),
                (short) c.taxYear(), (short) Math.min(days, 366), c.computedResidency(), c.computedBasis(), from,
                null));
        store.markSent(id, proposal);
        return view(store.find(id, false).orElseThrow(), null);
    }

    @PayTransactional
    public CheckView dismiss(UUID id) {
        Check c = writable(id);
        if (!"OPEN".equals(c.status())) {
            throw ApiException.conflict("residency-check-not-open", "Only an OPEN check can be dismissed");
        }
        store.setStatus(id, "DISMISSED");
        return view(store.find(id, false).orElseThrow(), null);
    }

    // ------------------------------------------------------------------------------------------------------------

    private List<CheckView> compute(UUID legalEntityId, int year, LocalDate asOf) {
        int minDays = minDays(legalEntityId, asOf);
        List<Subject> subjects = store.subjects(legalEntityId, year);
        Set<UUID> travelling = projections.personsWithStays(subjects.stream().map(Subject::personId).toList());
        List<CheckView> out = new ArrayList<>();
        Map<UUID, List<ResidencyDays.Stay>> stays = new HashMap<>();
        for (Subject s : subjects) {
            if (!travelling.contains(s.personId()) && !ResidencyDays.NON_RESIDENT.equals(s.peopleResidency())) {
                continue;
            }
            List<ResidencyDays.Stay> st = stays.computeIfAbsent(s.personId(), p -> projections.stays(p).stream()
                    .map(x -> new ResidencyDays.Stay(x.entryDate(), x.exitDate())).toList());
            ResidencyDays.Result r = ResidencyDays.check(st, year, asOf, minDays);
            boolean mismatch = !r.residency().equals(s.peopleResidency());
            Check next = new Check(null, s.personId(), s.employmentId(), legalEntityId, year, asOf,
                    r.daysInCalendarYear(), r.windowStart(), r.daysInWindow(), r.residency(), r.basis(),
                    s.peopleResidency(), mismatch ? "OPEN" : "NO_ACTION", null, null, null, 0);
            UUID id = save(store.latest(s.employmentId(), year), next, mismatch);
            out.add(view(store.find(id, false).orElseThrow(), s));
        }
        return out;
    }

    private UUID save(Optional<Check> latest, Check next, boolean mismatch) {
        if (latest.isEmpty()) {
            return store.insert(next);
        }
        Check l = latest.get();
        boolean same = l.computedResidency().equals(next.computedResidency());
        String status = switch (l.status()) {
            case "OPEN", "NO_ACTION" -> next.status();
            case "SENT" -> !same ? null : mismatch ? "SENT" : "ACCEPTED";
            case "ACCEPTED" -> !same || mismatch ? null : "ACCEPTED";
            case "DISMISSED" -> !same ? null : mismatch ? "DISMISSED" : "NO_ACTION";
            default -> null;
        };
        if (status == null) {
            return store.insert(next);
        }
        store.recompute(l.id(), withStatus(next, status));
        return l.id();
    }

    private static Check withStatus(Check c, String status) {
        return new Check(c.id(), c.personId(), c.employmentId(), c.legalEntityId(), c.taxYear(), c.asOf(),
                c.daysInCalendarYear(), c.windowStart(), c.daysInWindow(), c.computedResidency(), c.computedBasis(),
                c.peopleResidency(), status, c.peopleProposalId(), c.sentAt(), c.computedAt(), c.version());
    }

    private int minDays(UUID legalEntityId, LocalDate asOf) {
        LegalParameters lp = legal.getIfAvailable();
        Optional<BigDecimal> v = lp == null ? Optional.empty()
                : lp.value(PayrollLegalKeys.PIT_RESIDENCY_MIN_DAYS, new LegalParameters.Scope(legalEntityId, null),
                        asOf).map(LegalParameters.Value::asDecimal);
        return v.orElseThrow(() -> ApiException.unprocessable("legal-parameter-missing",
                PayrollLegalKeys.PIT_RESIDENCY_MIN_DAYS + " is not defined on " + asOf)).intValueExact();
    }

    private Check writable(UUID id) {
        Check c = store.find(id, true).orElseThrow(() -> ApiException.notFound("residency check", id));
        if (c.legalEntityId() == null
                || !access.canEmployee(PayrollPermissions.PIT_UPDATE, c.legalEntityId(), c.employmentId(),
                        PayAccess.Window.year(c.taxYear()))) {
            throw ApiException.notFound("residency check", id);
        }
        return c;
    }

    private void require(String permission, UUID legalEntityId) {
        if (legalEntityId == null) {
            throw ApiException.unprocessable("legal-entity-required", "The legal entity is required");
        }
        if (!authz.can(permission, new AuthorizationTarget.LegalEntity(legalEntityId))) {
            throw ApiException.notFound("legal entity", legalEntityId);
        }
    }

    private Map<UUID, Subject> subjects(UUID legalEntityId, int year) {
        Map<UUID, Subject> m = new HashMap<>();
        store.subjects(legalEntityId, year).forEach(s -> m.put(s.employmentId(), s));
        return m;
    }

    private CheckView view(Check c, Subject s) {
        String no = s == null ? null : s.employeeNo();
        String name = s == null ? null : s.fullName();
        if (s == null && c.employmentId() != null) {
            var p = projections.profile(c.employmentId()).orElse(null);
            if (p != null) {
                no = p.employeeNo();
                name = p.fullName();
            }
        }
        return new CheckView(c.id(), c.employmentId(), c.personId(), no, name, c.taxYear(), c.asOf(),
                c.daysInCalendarYear(), c.windowStart(), c.daysInWindow(), c.computedResidency(), c.computedBasis(),
                c.peopleResidency(), !c.computedResidency().equals(c.peopleResidency()), c.status(),
                c.peopleProposalId(), c.sentAt(), c.version());
    }
}
