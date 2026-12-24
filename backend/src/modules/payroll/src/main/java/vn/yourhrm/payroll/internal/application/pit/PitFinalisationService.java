package vn.yourhrm.payroll.internal.application.pit;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.core.api.LegalEntityProfiles;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.domain.calc.CalcError;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.LegalSource;
import vn.yourhrm.payroll.internal.domain.pit.AnnualPit;
import vn.yourhrm.payroll.internal.application.pitretro.PitRetroService;
import vn.yourhrm.payroll.internal.application.priorincome.PriorIncomeService;
import vn.yourhrm.payroll.internal.application.run.PayAccess;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore.ProfileRow;
import vn.yourhrm.payroll.internal.infra.pit.FinalisationAuthStore;
import vn.yourhrm.payroll.internal.infra.pit.FinalisationAuthStore.Auth;
import vn.yourhrm.payroll.internal.infra.pit.PitFinalisationStore;
import vn.yourhrm.payroll.internal.infra.pit.PitFinalisationStore.Finalisation;
import vn.yourhrm.payroll.internal.infra.pit.PitFinalisationStore.Line;
import vn.yourhrm.payroll.internal.infra.pit.PitStore;
import vn.yourhrm.payroll.internal.infra.pit.PitStore.Opening;
import vn.yourhrm.payroll.internal.infra.pit.PitStore.Withholding;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.legal.LegalParameters;

/**
 * Year-end PIT recalculation of the employees who authorised the employer (BR-PAY-057, BR-PAY-070, US-PAY-080;
 * {@code [verify-legal]}). For each AUTHORISED employment of the legal entity and year: the income the legal entity paid
 * in the year (frozen runs, SUBMITTED or later, by tax month; plus the opening balances of the months before go-live,
 * BR-SAAS-089 / ADR-0037), the self deduction for 12 months, the dependants for their registered months as known now
 * (late registrations included, BR-PAY-060), the annual schedule of the tax year ({@link AnnualPit}). A group transfer
 * accepted by C&amp;B (override of OTHER_EMPLOYER_IN_YEAR, BR-PAY-063) adds the income of the tenant's other legal
 * entities. The result is a refund or extra withholding per employee, held on the 05-1 annex lines of the
 * {@code pay.pit_finalisation} of the legal entity and year.
 *
 * <p>A CALCULATED finalisation is recalculated in place; approving it freezes the authorisations and marks every
 * refund / extra withholding PENDING, to be paid or withheld by a run (the run reads
 * {@link PitFinalisationStore#pendingAdjustments}) or settled outside payroll by C&amp;B. Needs
 * {@code pay.pit.declaration} on the legal entity.
 */
@Service
public class PitFinalisationService {

    public static final String ANNEX_RESIDENT = "05_1";
    static final int SELF_MONTHS = 12;

    /**
     * An annex line: 05-1 (authorised = recalculated), 05-2 (flat rate; {@code casualPayeeId} for casual payees) or 05-3
     * (a dependant of an authorised employee: {@code dependantId}, months). {@code previousRefund} / {@code
     * previousPayable}: the same employment's amounts in the exported finalisation a supplementary one corrects (the
     * adjustment to settle is the difference).
     */
    public record LineView(UUID id, String annexCode, boolean authorised, UUID employmentId, UUID casualPayeeId,
            String employeeNo, String fullName, boolean nonResident, BigDecimal taxable, BigDecimal siDeduction,
            BigDecimal otherDeduction, int selfMonths, int dependantMonths, BigDecimal familyDeduction,
            BigDecimal assessable, BigDecimal pitDue, BigDecimal pitWithheld, BigDecimal refund, BigDecimal payable,
            UUID dependantId, String fromMonth, String toMonth, String relationshipCode, List<String> missingMonths,
            List<String> notes, String adjustmentStatus, UUID adjustmentRunId, String adjustmentNote,
            BigDecimal previousRefund, BigDecimal previousPayable) {
    }

    /** {@code employees} and the totals are of the authorised (recalculated) employees. */
    public record FinalisationView(UUID id, UUID legalEntityId, String leTaxCode, String taxAuthorityCode,
            int taxYear, String status, boolean supplementary, int supplementSeq, Instant calculatedAt,
            Instant approvedAt, int employees, BigDecimal pitDueTotal, BigDecimal pitWithheldTotal,
            BigDecimal refundTotal, BigDecimal payableTotal, String formVersion, String xmlSha256, Instant exportedAt,
            String submissionRef, List<LineView> lines, int version) {
    }

    public record AdjustmentRequest(String status, UUID runId, String note) {
    }

    private final PitFinalisationStore store;
    private final FinalisationAuthStore auths;
    private final PitStore pit;
    private final ProjectionStore projections;
    private final AuthorizationService authz;
    private final ObjectProvider<LegalParameters> legal;
    private final ObjectProvider<LegalEntityProfiles> profiles;
    private final JsonMapper json;
    private final PitQttAnnexes annexes;
    private final PayAccess access;
    /** BR-PAY-063 (Dev3 pay-p2): income of a previous employer of the group in the year. */
    private final PriorIncomeService priorIncome;
    /** BR-PAY-064 (Dev3 pay-p2): retro pay taxed in its origin month. */
    private final PitRetroService pitRetro;

    PitFinalisationService(PitFinalisationStore store, FinalisationAuthStore auths, PitStore pit,
            ProjectionStore projections, AuthorizationService authz, ObjectProvider<LegalParameters> legal,
            ObjectProvider<LegalEntityProfiles> profiles, JsonMapper json, PitQttAnnexes annexes,
            PayAccess access, PriorIncomeService priorIncome, PitRetroService pitRetro) {
        this.priorIncome = priorIncome;
        this.pitRetro = pitRetro;
        this.access = access;
        this.annexes = annexes;
        this.store = store;
        this.auths = auths;
        this.pit = pit;
        this.projections = projections;
        this.authz = authz;
        this.legal = legal;
        this.profiles = profiles;
        this.json = json;
    }

    /** Calculates (or recalculates) the finalisation of the legal entity and year. */
    @PayTransactional
    public FinalisationView calculate(UUID legalEntityId, Integer taxYear) {
        if (legalEntityId == null || taxYear == null) {
            throw ApiException.unprocessable("finalisation-scope-required", "The legal entity and tax year are required");
        }
        scope(legalEntityId);
        int year = taxYear;
        LegalEntityProfiles.Profile le = Optional.ofNullable(profiles.getIfAvailable())
                .flatMap(p -> p.asOf(legalEntityId, LocalDate.of(year, 12, 31)))
                .orElseThrow(() -> ApiException.notFound("Legal entity", legalEntityId));
        if (le.taxCode() == null || le.taxCode().isBlank()) {
            throw ApiException.unprocessable("le-tax-code-missing", "The legal entity has no tax code");
        }
        if (le.taxAuthorityCode() == null || le.taxAuthorityCode().isBlank()) {
            throw ApiException.unprocessable("tax-authority-missing", "The legal entity has no managing tax authority");
        }
        Optional<Finalisation> latest = store.latest(legalEntityId, year, true);
        UUID id;
        if (latest.isPresent() && Set.of("DRAFT", "CALCULATED").contains(latest.get().status())) {
            id = latest.get().id();
            store.recalculated(id, le.taxCode().strip(), le.taxAuthorityCode().strip());
            store.deleteAuthorisedLines(id, ANNEX_RESIDENT);
        } else if (latest.isPresent() && Set.of("EXPORTED", "SUBMITTED").contains(latest.get().status())) {
            // a supplementary finalisation (US-PAY-081): the full corrected figures, supplement_seq + 1
            id = store.insert(legalEntityId, le.taxCode().strip(), le.taxAuthorityCode().strip(), year,
                    store.nextSupplement(legalEntityId, year));
        } else if (latest.isPresent()) {
            throw ApiException.conflict("finalisation-approved",
                    "The PIT finalisation of " + year + " is already " + latest.get().status());
        } else {
            id = store.insert(legalEntityId, le.taxCode().strip(), le.taxAuthorityCode().strip(), year,
                    store.nextSupplement(legalEntityId, year));
        }
        LegalSource ls = legalSource(legalEntityId);
        Set<UUID> authorised = new java.util.LinkedHashSet<>();
        for (Auth a : auths.list(legalEntityId, year, "AUTHORISED")) {
            store.insertLine(line(id, a, year, ls));
            authorised.add(a.employmentId());
        }
        annexes.rebuild(id, legalEntityId, year, authorised);
        return view(store.find(id, false).orElseThrow());
    }

    @PayTransactional(readOnly = true)
    public FinalisationView get(UUID id) {
        return view(visible(id, false));
    }

    /** The current finalisation of the legal entity and year. */
    @PayTransactional(readOnly = true)
    public FinalisationView current(UUID legalEntityId, int taxYear) {
        scope(legalEntityId);
        return view(store.latest(legalEntityId, taxYear, false)
                .orElseThrow(() -> ApiException.notFound("PIT finalisation", legalEntityId)));
    }

    /**
     * CALCULATED → APPROVED, when it still matches the authorisations (an authorisation given or withdrawn since the
     * calculation makes it stale). Refunds and extra withholdings become PENDING.
     */
    @PayTransactional
    public FinalisationView approve(UUID id) {
        Finalisation f = visible(id, true);
        if (!"CALCULATED".equals(f.status())) {
            throw ApiException.conflict("finalisation-not-calculated", "Only a CALCULATED finalisation can be approved");
        }
        Set<UUID> authorised = auths.list(f.legalEntityId(), f.taxYear(), "AUTHORISED").stream()
                .map(Auth::employmentId).collect(Collectors.toSet());
        Set<UUID> calculated = store.lines(id).stream().filter(l -> l.authorised() && ANNEX_RESIDENT.equals(l.annexCode())).map(Line::employmentId)
                .collect(Collectors.toSet());
        if (!authorised.equals(calculated)) {
            throw ApiException.conflict("finalisation-stale",
                    "The authorisations changed since the calculation; recalculate first");
        }
        store.setStatus(id, "CALCULATED", "APPROVED");
        store.markAdjustmentsPending(id, previous(f).map(Finalisation::id).orElse(null));
        return view(store.find(id, false).orElseThrow());
    }

    /** CALCULATED / DRAFT → CANCELLED. */
    @PayTransactional
    public FinalisationView cancel(UUID id) {
        Finalisation f = visible(id, true);
        if (!"CALCULATED".equals(f.status()) && !"DRAFT".equals(f.status())) {
            throw ApiException.conflict("finalisation-not-cancellable",
                    "Only a DRAFT or CALCULATED finalisation can be cancelled");
        }
        store.setStatus(id, f.status(), "CANCELLED");
        return view(store.find(id, false).orElseThrow());
    }

    /**
     * Records how a PENDING refund / extra withholding was handled: INCLUDED in a run (its id) or SETTLED outside
     * payroll (a note, e.g. the employee paid the tax authority directly).
     */
    @PayTransactional
    public LineView adjust(UUID lineId, AdjustmentRequest r) {
        Line l = store.line(lineId, true).orElseThrow(() -> ApiException.notFound("finalisation line", lineId));
        Finalisation of = visible(l.finalisationId(), false);
        if (!access.employmentVisible(l.employmentId(), PayAccess.Window.year(of.taxYear()))) {
            throw ApiException.notFound("finalisation line", lineId);
        }
        String st = r.status() == null ? "" : r.status().strip().toUpperCase(Locale.ROOT);
        if (!"PENDING".equals(l.adjustmentStatus())) {
            throw ApiException.conflict("adjustment-not-pending", "Only a PENDING adjustment can be settled");
        }
        String note = r.note() == null || r.note().isBlank() ? null : r.note().strip();
        if ("INCLUDED".equals(st)) {
            if (r.runId() == null) {
                throw ApiException.unprocessable("adjustment-run-required", "Give the run that paid or withheld it");
            }
        } else if ("SETTLED".equals(st)) {
            if (note == null) {
                throw ApiException.unprocessable("adjustment-note-required", "Say how it was settled");
            }
        } else {
            throw ApiException.unprocessable("invalid-adjustment-status", "The status is INCLUDED or SETTLED");
        }
        store.setAdjustment(lineId, st, "INCLUDED".equals(st) ? r.runId() : null, note);
        return lineView(store.line(lineId, false).orElseThrow());
    }

    // ---------------------------------------------------------------------------------------------------- helpers

    private Line line(UUID finalisationId, Auth a, int year, LegalSource ls) {
        List<String> notes = new ArrayList<>();
        ProfileRow profile = projections.profile(a.employmentId()).orElse(null);
        boolean groupTransfer = a.override() && auths.subject(a.employmentId(), year)
                .map(FinalisationAuthStore.Subject::otherEmployerInYear).orElse(false);
        if (groupTransfer) {
            notes.add("group-transfer: income of the tenant's other legal entities included (BR-PAY-063)");
        }
        // month x source -> amounts
        Map<String, BigDecimal[]> months = new TreeMap<>();
        // Dev3 pay-p2 (BR-PAY-063): recorded prior-employer income replaces the runs of its source legal entity
        Set<UUID> covered = new java.util.HashSet<>();
        for (var p : priorIncome.forFinalisation(a.employmentId(), year)) {
            if (p.sourceLegalEntityId() != null) {
                covered.add(p.sourceLegalEntityId());
            }
            add(months, p.fromMonth() + "|PRIOR", p.taxable(), p.insurance(), p.other(), p.withheld());
            notes.add("prior-employer-income: " + ("EXTERNAL".equals(p.sourceKind()) ? p.sourceEmployerName()
                    : "legal entity " + p.sourceLegalEntityId()) + " " + p.fromMonth().toString().substring(0, 7)
                    + ".." + p.toMonth().toString().substring(0, 7) + " (BR-PAY-063)");
        }
        for (Withholding w : pit.ofPersonYear(a.personId(), year)) {
            if (covered.contains(w.legalEntityId())) {
                continue;
            }
            if (groupTransfer || w.legalEntityId().equals(a.legalEntityId())) {
                add(months, w.taxMonth() + "|RUN", w.taxable(), w.siDeduction(), w.otherDeduction(), w.pit());
            }
        }
        // Dev3 pay-p2 (BR-PAY-064): retro pay taxed in its origin month is counted there (the paying run's PIT
        // base left it out and its PIT_RETRO deduction withheld / refunded the origin-month difference). PAY-P2-20:
        // per person, as the withholdings above: every employment of the tenant (group transfer) or of this legal
        // entity
        for (var x : pitRetro.forFinalisationOfPerson(a.personId(), year)) {
            if (covered.contains(x.legalEntityId())
                    || !groupTransfer && !x.legalEntityId().equals(a.legalEntityId())) {
                continue;
            }
            add(months, x.originMonth() + "|RETRO_PIT", x.taxableDelta(), BigDecimal.ZERO, BigDecimal.ZERO,
                    x.taxDelta());
        }
        for (Opening o : pit.openingOfPersonYear(a.personId(), year)) {
            if (covered.contains(o.legalEntityId())
                    || !groupTransfer && !o.legalEntityId().equals(a.legalEntityId())) {
                continue;
            }
            String key = o.month() + "|OPENING";
            switch (o.code()) {
                case "TAXABLE" -> add(months, key, o.amount(), BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO);
                case "SI_EE", "HI_EE", "UI_EE" ->
                        add(months, key, BigDecimal.ZERO, o.amount(), BigDecimal.ZERO, BigDecimal.ZERO);
                case "OTHER_DEDUCTION" ->
                        add(months, key, BigDecimal.ZERO, BigDecimal.ZERO, o.amount(), BigDecimal.ZERO);
                case "PIT_WITHHELD" -> add(months, key, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, o.amount());
                default -> {
                }
            }
        }
        List<AnnualPit.Month> list = new ArrayList<>();
        for (Map.Entry<String, BigDecimal[]> e : months.entrySet()) {
            String[] k = e.getKey().split("\\|");
            BigDecimal[] v = e.getValue();
            list.add(new AnnualPit.Month(LocalDate.parse(k[0]), k[1], v[0], v[1], v[2], v[3]));
        }
        int dependantMonths = 0;
        for (int m = 1; m <= 12; m++) {
            dependantMonths += projections.dependantCount(a.employmentId(), LocalDate.of(year, m, 1));
        }
        AnnualPit.Result r;
        try {
            r = AnnualPit.compute(list, SELF_MONTHS, dependantMonths, ls, year,
                    profile == null ? null : profile.hireDate(), profile == null ? null : profile.endDate());
        } catch (CalcError e) {
            throw ApiException.unprocessable(e.code(), e.getMessage());
        }
        if (list.isEmpty()) {
            notes.add("no-income: no frozen run or opening balance in the year");
        }
        if (!r.missingMonths().isEmpty()) {
            notes.add("months-missing: no frozen run or opening balance (go-live gap, BR-SAAS-089)");
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("months", r.months().stream().map(d -> d.toString().substring(0, 7)).toList());
        detail.put("missingMonths", r.missingMonths().stream().map(d -> d.toString().substring(0, 7)).toList());
        detail.put("openingMonths", list.stream().filter(m -> "OPENING".equals(m.source()))
                .map(m -> m.month().toString().substring(0, 7)).distinct().toList());
        detail.put("notes", notes);
        return new Line(null, finalisationId, ANNEX_RESIDENT, a.employmentId(), a.personId(), null, true,
                r.taxable(),
                r.assessable(), r.familyDeduction(), r.selfMonths(), r.dependantMonths(), r.insurance(),
                r.otherDeductions(), r.due(), r.withheld(), r.refund(), r.payable(), json.writeValueAsString(detail),
                "NONE", null, null, null, null);
    }

    private static void add(Map<String, BigDecimal[]> months, String key, BigDecimal taxable, BigDecimal ins,
            BigDecimal other, BigDecimal withheld) {
        BigDecimal[] v = months.computeIfAbsent(key, k -> new BigDecimal[] {BigDecimal.ZERO, BigDecimal.ZERO,
                BigDecimal.ZERO, BigDecimal.ZERO});
        v[0] = v[0].add(nz(taxable));
        v[1] = v[1].add(nz(ins));
        v[2] = v[2].add(nz(other));
        v[3] = v[3].add(nz(withheld));
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    private LegalSource legalSource(UUID legalEntityId) {
        LegalParameters lp = legal.getIfAvailable();
        return (key, asOf) -> lp == null ? Optional.empty()
                : lp.value(key, new LegalParameters.Scope(legalEntityId, null), asOf).map(LegalParameters.Value::value);
    }

    private void scope(UUID legalEntityId) {
        if (!authz.can(PayrollPermissions.PIT_DECLARATION, new AuthorizationTarget.LegalEntity(legalEntityId))) {
            throw ApiException.notFound("legal entity", legalEntityId);
        }
    }

    private Finalisation visible(UUID id, boolean lock) {
        Finalisation f = store.find(id, lock).orElseThrow(() -> ApiException.notFound("PIT finalisation", id));
        if (!authz.can(PayrollPermissions.PIT_DECLARATION, new AuthorizationTarget.LegalEntity(f.legalEntityId()))) {
            throw ApiException.notFound("PIT finalisation", id);
        }
        return f;
    }

    private Optional<Finalisation> previous(Finalisation f) {
        return f.supplementary() ? store.previousExported(f.legalEntityId(), f.taxYear(), f.supplementSeq())
                : Optional.empty();
    }

    /** The view for the current user: confidential employees' lines left out. */
    FinalisationView view(Finalisation f) {
        return view(f, false);
    }

    /** {@code all}: every line, for the statutory file and indicators (the caller checked the file rule). */
    FinalisationView view(Finalisation f, boolean all) {
        Map<UUID, Line> before = previous(f).map(p -> store.lines(p.id()).stream()
                        .filter(l -> l.authorised() && ANNEX_RESIDENT.equals(l.annexCode()))
                        .collect(Collectors.toMap(Line::employmentId, l -> l, (x, y) -> x)))
                .orElse(Map.of());
        List<LineView> lines = store.lines(f.id()).stream()
                .map(l -> lineView(l, l.employmentId() == null ? null : before.get(l.employmentId())))
                .toList();
        BigDecimal due = BigDecimal.ZERO;
        BigDecimal withheld = BigDecimal.ZERO;
        BigDecimal refund = BigDecimal.ZERO;
        BigDecimal payable = BigDecimal.ZERO;
        int employees = 0;
        for (LineView l : lines) {
            if (!l.authorised() || !ANNEX_RESIDENT.equals(l.annexCode())) {
                continue;
            }
            employees++;
            due = due.add(nz(l.pitDue()));
            withheld = withheld.add(nz(l.pitWithheld()));
            refund = refund.add(nz(l.refund()));
            payable = payable.add(nz(l.payable()));
        }
        // the legal entity's totals stay; the lines of confidential employees are left out (BR-PAY-120, P19-02)
        List<LineView> shown = all ? lines
                : access.visible(lines, LineView::employmentId, l -> PayAccess.Window.year(f.taxYear()));
        return new FinalisationView(f.id(), f.legalEntityId(), f.leTaxCode(), f.taxAuthorityCode(), f.taxYear(),
                f.status(), f.supplementary(), f.supplementSeq(), f.calculatedAt(), f.approvedAt(), employees, due,
                withheld, refund, payable, f.formVersion(), f.xmlSha256(), f.exportedAt(), f.submissionRef(), shown,
                f.version());
    }

    private LineView lineView(Line l) {
        Line before = null;
        Finalisation f = store.find(l.finalisationId(), false).orElse(null);
        if (f != null && l.authorised() && ANNEX_RESIDENT.equals(l.annexCode())) {
            before = previous(f).flatMap(p -> store.lines(p.id()).stream()
                    .filter(x -> x.authorised() && ANNEX_RESIDENT.equals(x.annexCode())
                            && x.employmentId().equals(l.employmentId()))
                    .findFirst()).orElse(null);
        }
        return lineView(l, before);
    }

    @SuppressWarnings("unchecked")
    LineView lineView(Line l, Line before) {
        Map<String, Object> d = l.detailJson() == null ? Map.of() : json.readValue(l.detailJson(), Map.class);
        List<String> missing = (List<String>) d.getOrDefault("missingMonths", List.of());
        List<String> notes = (List<String>) d.getOrDefault("notes", List.of());
        Object dep = d.get("dependantId");
        boolean prior = before != null && l.authorised() && ANNEX_RESIDENT.equals(l.annexCode());
        return new LineView(l.id(), l.annexCode(), l.authorised(), l.employmentId(), l.casualPayeeId(),
                l.employeeNo(), l.fullName(), Boolean.TRUE.equals(d.get("nonResident")), l.taxable(),
                l.siDeduction(), l.otherDeduction(), l.selfMonths(), l.dependantMonths(), l.familyDeduction(),
                l.assessable(), l.pitDue(), l.pitWithheld(), l.refund(), l.payable(),
                dep == null ? null : UUID.fromString(dep.toString()), (String) d.get("fromMonth"),
                (String) d.get("toMonth"), (String) d.get("relationshipCode"), missing, notes, l.adjustmentStatus(),
                l.adjustmentRunId(), l.adjustmentNote(), prior ? nz(before.refund()) : null,
                prior ? nz(before.payable()) : null);
    }
}
