package vn.yourhrm.payroll.internal.application.costalloc;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.run.RunAccess;
import vn.yourhrm.payroll.internal.domain.costalloc.CostAllocator;
import vn.yourhrm.payroll.internal.domain.costalloc.CostAllocator.Allocation;
import vn.yourhrm.payroll.internal.domain.costalloc.CostAllocator.Basis;
import vn.yourhrm.payroll.internal.domain.costalloc.CostAllocator.Share;
import vn.yourhrm.payroll.internal.domain.costalloc.CostAllocator.Target;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.costalloc.CostAllocStore;
import vn.yourhrm.payroll.internal.infra.costalloc.CostAllocStore.AllocationRow;
import vn.yourhrm.payroll.internal.infra.costalloc.CostAllocStore.CostRow;
import vn.yourhrm.payroll.internal.infra.costalloc.CostAllocStore.HoursRow;
import vn.yourhrm.payroll.internal.infra.costalloc.CostAllocStore.RuleRow;
import vn.yourhrm.payroll.internal.infra.gl.GlJournalStore;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore;
import vn.yourhrm.payroll.internal.infra.run.RunStore.RunRow;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Cost allocation (BR-PAY-114, Phase 2): rules, project hours and the allocation of an approved run's employee cost
 * (gross + employer contributions + KPCĐ) to cost centres / projects, which the GL journal then posts.
 *
 * <ul>
 * <li>Rules per legal entity, optionally narrowed to an org unit or one employment (the narrowest in force on the
 * period's last day wins): PERCENT splits summing to 100, or PROJECT_TIME by the project hours of the month. No rule =
 * the employee's default cost centre (Phase 1 behaviour).</li>
 * <li>Project hours per employment x month x target are entered here or imported (PAY-P2-07 / PAY-P2-32). Decision
 * PAY-P2C-11: no T&amp;A source (IF-PAY-C-26) in Phase 2, project time tracking is T&amp;A Phase 3 (backlog
 * {@code ATT-BL-PROJECT-TIME}); the {@code projectCode} of a T&amp;A business trip is not project hours.</li>
 * <li>A run is allocated when APPROVED, PAID or CLOSED, again as often as needed until its GL journal was exported
 * (409 {@code gl-journal-exported}); each allocation replaces the previous one. A run never allocated posts the GL
 * exactly as in Phase 1.</li>
 * </ul>
 * Permissions {@code pay.costalloc.view/update} on the legal entity (outside it: 404).
 */
@Service
public class CostAllocationService {

    static final Set<String> RUN_STATUSES = Set.of("APPROVED", "PAID", "CLOSED");

    public record SplitInput(UUID costCentreId, String projectCode, BigDecimal pct) {
    }

    public record RuleInput(UUID legalEntityId, UUID orgUnitId, UUID employmentId, String basis,
            List<SplitInput> splits, LocalDate validFrom, LocalDate validTo, String note) {
    }

    public record RuleView(UUID id, UUID legalEntityId, UUID orgUnitId, UUID employmentId, String basis,
            List<SplitInput> splits, LocalDate validFrom, LocalDate validTo, String note, int version) {
    }

    public record HoursInput(UUID employmentId, UUID costCentreId, String projectCode, BigDecimal hours) {
    }

    public record HoursView(UUID id, UUID employmentId, LocalDate periodMonth, UUID costCentreId, String projectCode,
            BigDecimal hours, String source) {
    }

    public record ShareView(UUID costCentreId, String projectCode, String basis, BigDecimal pct, BigDecimal amount) {
    }

    public record EmployeeView(UUID employmentId, BigDecimal cost, List<ShareView> shares, String note) {
    }

    public record RunAllocationView(UUID runId, LocalDate periodMonth, int employees, BigDecimal totalCost,
            BigDecimal allocated, List<EmployeeView> items) {
    }

    private final CostAllocStore store;
    private final GlJournalStore journals;
    private final ProjectionStore projections;
    private final RunAccess runs;
    private final AuthorizationService authz;

    CostAllocationService(CostAllocStore store, GlJournalStore journals, ProjectionStore projections, RunAccess runs,
            AuthorizationService authz) {
        this.store = store;
        this.journals = journals;
        this.projections = projections;
        this.runs = runs;
        this.authz = authz;
    }

    // ============================================================================================ rules

    @PayTransactional(readOnly = true)
    public List<RuleView> rules(UUID legalEntityId) {
        return store.rules(legalEntityId).stream()
                .filter(r -> can(PayrollPermissions.COSTALLOC_VIEW, r.legalEntityId()))
                .map(CostAllocationService::view).toList();
    }

    @PayTransactional
    public RuleView create(RuleInput in) {
        Valid v = validate(in);
        UUID id = store.insert(in.legalEntityId(), in.orgUnitId(), in.employmentId(), v.basis().name(), v.splits(),
                in.validFrom(), in.validTo(), blank(in.note()));
        return view(store.rule(id).orElseThrow());
    }

    @PayTransactional
    public RuleView update(UUID id, RuleInput in, Integer version) {
        RuleRow r = writableRule(id);
        Valid v = validate(new RuleInput(r.legalEntityId(), r.orgUnitId(), r.employmentId(), in.basis(), in.splits(),
                in.validFrom(), in.validTo(), in.note()));
        if (!store.update(id, v.basis().name(), v.splits(), in.validFrom(), in.validTo(), blank(in.note()),
                requireVersion(version))) {
            throw stale();
        }
        return view(store.rule(id).orElseThrow());
    }

    @PayTransactional
    public void delete(UUID id, Integer version) {
        writableRule(id);
        if (!store.delete(id, requireVersion(version))) {
            throw stale();
        }
    }

    private record Valid(Basis basis, List<Target> splits) {
    }

    private Valid validate(RuleInput in) {
        if (in == null || in.legalEntityId() == null || in.validFrom() == null) {
            throw ApiException.unprocessable("rule-required", "The legal entity and the first day are required");
        }
        if (!can(PayrollPermissions.COSTALLOC_UPDATE, in.legalEntityId())) {
            throw ApiException.notFound("legal entity", in.legalEntityId());
        }
        if (in.orgUnitId() != null && in.employmentId() != null) {
            throw ApiException.unprocessable("one-scope", "A rule is for an org unit or for one employment, not both");
        }
        if (in.employmentId() != null && projections.profile(in.employmentId())
                .filter(p -> in.legalEntityId().equals(p.legalEntityId())).isEmpty()) {
            throw ApiException.unprocessable("employment-not-found", "The employment is not known to Payroll in the"
                    + " legal entity");
        }
        if (in.validTo() != null && !in.validTo().isAfter(in.validFrom())) {
            throw ApiException.unprocessable("invalid-period", "The end (exclusive) must be after the first day");
        }
        Basis basis;
        try {
            basis = Basis.valueOf(in.basis() == null ? "" : in.basis().strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            basis = null;
        }
        if (basis != Basis.PERCENT && basis != Basis.PROJECT_TIME) {
            throw ApiException.unprocessable("invalid-basis", "The basis is PERCENT or PROJECT_TIME");
        }
        List<Target> splits = in.splits() == null ? List.of() : in.splits().stream()
                .map(s -> new Target(s.costCentreId(), CostAllocator.projectCode(s.projectCode()), s.pct())).toList();
        if (basis == Basis.PERCENT) {
            String error = CostAllocator.checkPercent(splits);
            if (error != null) {
                throw ApiException.unprocessable(error, "PERCENT splits name a cost centre or project code each"
                        + " (letters, digits, space . _ - /, at most 50), once, with a percentage above 0 (4 decimals"
                        + " at most), and add up to 100");
            }
        } else if (!splits.isEmpty()) {
            throw ApiException.unprocessable("splits-not-allowed", "A PROJECT_TIME rule takes its shares from the"
                    + " project hours; it has no splits");
        }
        return new Valid(basis, splits);
    }

    private RuleRow writableRule(UUID id) {
        return store.rule(id).filter(r -> can(PayrollPermissions.COSTALLOC_UPDATE, r.legalEntityId()))
                .orElseThrow(() -> ApiException.notFound("cost allocation rule", id));
    }

    // ============================================================================================ hours

    @PayTransactional(readOnly = true)
    public List<HoursView> hours(LocalDate month, UUID employmentId) {
        LocalDate m = month(month);
        return store.hours(m, employmentId).stream()
                .filter(h -> employmentVisible(h.employmentId(), PayrollPermissions.COSTALLOC_VIEW))
                .map(CostAllocationService::view).toList();
    }

    /** Sets the hours of the month for the given employments x targets (replacing the same target's hours). */
    @PayTransactional
    public List<HoursView> saveHours(LocalDate month, List<HoursInput> rows) {
        LocalDate m = month(month);
        if (rows == null || rows.isEmpty()) {
            throw ApiException.unprocessable("rows-required", "At least one row is required");
        }
        for (int i = 0; i < rows.size(); i++) {
            HoursInput h = rows.get(i);
            if (h == null || h.employmentId() == null || !employmentVisible(h.employmentId(),
                    PayrollPermissions.COSTALLOC_UPDATE)) {
                throw ApiException.unprocessable("employment-not-found", "Row " + (i + 1) + ": the employment is not"
                        + " known to Payroll", Map.of("row", i + 1));
            }
            String project = CostAllocator.projectCode(h.projectCode());
            if (h.costCentreId() == null && project == null) {
                throw ApiException.unprocessable("target-required", "Row " + (i + 1) + ": a cost centre or a project"
                        + " code is required", Map.of("row", i + 1));
            }
            if (project != null && !CostAllocator.validProjectCode(project)) {
                throw ApiException.unprocessable("invalid-project-code", "Row " + (i + 1) + ": the project code has"
                        + " letters, digits, space . _ - / and at most " + CostAllocator.PROJECT_CODE_MAX
                        + " characters", Map.of("row", i + 1));
            }
            if (h.hours() == null || h.hours().signum() <= 0 || h.hours().compareTo(BigDecimal.valueOf(744)) > 0
                    || h.hours().scale() > 2) {
                throw ApiException.unprocessable("invalid-hours", "Row " + (i + 1) + ": hours are above 0, at most"
                        + " 744, with 2 decimals at most", Map.of("row", i + 1));
            }
        }
        for (HoursInput h : rows) {
            store.upsertHours(h.employmentId(), m, h.costCentreId(), CostAllocator.projectCode(h.projectCode()),
                    h.hours(), "MANUAL");
        }
        return hours(m, null);
    }

    /**
     * One row of the project-hours import ({@link ProjectHoursImport}, PAY-P2-07): checks it like a grid row and,
     * when {@code write}, upserts it with source IMPORT. Runs in the caller's Payroll transaction.
     *
     * @return the row written, null when only checked
     */
    CostAllocStore.Upserted importHours(UUID legalEntityId, String employeeNo, LocalDate month, String projectCode,
            BigDecimal hours, boolean write) {
        if (legalEntityId == null) {
            throw ApiException.unprocessable("legal-entity-required", "The legal entity is required (column or job)");
        }
        if (employeeNo == null || employeeNo.isBlank()) {
            throw ApiException.unprocessable("employee-required", "The employee number is required");
        }
        UUID employment = projections.employmentByNumber(legalEntityId, employeeNo)
                .filter(e -> employmentVisible(e, PayrollPermissions.COSTALLOC_UPDATE))
                .orElseThrow(() -> ApiException.unprocessable("employment-not-found", "Employee " + employeeNo.strip()
                        + " is not known to Payroll in the legal entity"));
        String project = CostAllocator.projectCode(projectCode);
        if (project == null || !CostAllocator.validProjectCode(project)) {
            throw ApiException.unprocessable("invalid-project-code", "The project code is required: letters, digits,"
                    + " space . _ - / and at most " + CostAllocator.PROJECT_CODE_MAX + " characters");
        }
        if (hours == null || hours.signum() <= 0 || hours.compareTo(BigDecimal.valueOf(744)) > 0
                || hours.stripTrailingZeros().scale() > 2) {
            throw ApiException.unprocessable("invalid-hours", "Hours are above 0, at most 744, with 2 decimals at"
                    + " most");
        }
        return write ? store.upsertHours(employment, month(month), null, project, hours.setScale(2,
                java.math.RoundingMode.UNNECESSARY), "IMPORT") : null;
    }

    /** Rollback of a project-hours import job: the rows it created. */
    void undoImportedHours(List<UUID> ids) {
        store.deleteHours(ids);
    }

    @PayTransactional
    public void deleteHours(UUID id) {
        if (store.hoursEmployment(id).filter(e -> employmentVisible(e, PayrollPermissions.COSTALLOC_UPDATE)).isEmpty()
                || !store.deleteHours(id)) {
            throw ApiException.notFound("project hours", id);
        }
    }

    // ============================================================================================ run

    /** Allocates the run's employee cost by the rules in force on the period's last day; replaces any earlier one. */
    @PayTransactional
    public RunAllocationView allocate(UUID runId) {
        RunRow run = runs.visible(runId, PayrollPermissions.COSTALLOC_UPDATE, true);
        if (!RUN_STATUSES.contains(run.status())) {
            throw ApiException.conflict("run-not-approved", "The cost of an approved run is allocated (it is "
                    + run.status() + ")");
        }
        if (journals.journals(runId).stream().anyMatch(j -> "EXPORTED".equals(j.status()))) {
            throw ApiException.conflict("gl-journal-exported", "The run's GL journal was already exported to the"
                    + " ERP; its allocation can no longer change");
        }
        LocalDate month = run.periodMonth();
        LocalDate lastDay = month.withDayOfMonth(month.lengthOfMonth());
        List<RuleRow> rules = store.rulesInForce(run.legalEntityId(), lastDay);
        Map<UUID, List<HoursRow>> hours = new java.util.HashMap<>();
        store.hours(month, null).forEach(h -> hours.computeIfAbsent(h.employmentId(), k -> new ArrayList<>()).add(h));

        store.deleteAllocation(runId);
        Map<UUID, String> notes = new java.util.HashMap<>();
        for (CostRow c : store.runCosts(runId, month)) {
            RuleRow rule = ruleFor(rules, c);
            Basis basis = rule == null ? null : Basis.valueOf(rule.basis());
            List<Target> targets = basis == Basis.PROJECT_TIME
                    ? hours.getOrDefault(c.employmentId(), List.of()).stream()
                            .map(h -> new Target(h.costCentreId(), h.projectCode(), h.hours())).toList()
                    : rule == null ? List.of() : rule.splits();
            Allocation a = CostAllocator.allocate(c.cost(), basis, targets, c.costCentreId());
            if (a.note() != null) {
                notes.put(c.employmentId(), a.note());
            }
            for (Share s : a.shares()) {
                store.insertAllocation(runId, c.runEmployeeId(), c.employmentId(), month, s.costCentreId(),
                        s.projectCode(), s.basis().name(), s.pct(), s.amount());
            }
        }
        return view(run, notes);
    }

    @PayTransactional(readOnly = true)
    public RunAllocationView allocation(UUID runId) {
        return view(runs.visible(runId, PayrollPermissions.COSTALLOC_VIEW, false), Map.of());
    }

    private RunAllocationView view(RunRow run, Map<UUID, String> notes) {
        Map<UUID, List<AllocationRow>> by = store.allocationByEmployment(run.id());
        List<EmployeeView> items = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        BigDecimal allocated = BigDecimal.ZERO;
        for (CostRow c : store.runCosts(run.id(), run.periodMonth())) {
            List<ShareView> shares = by.getOrDefault(c.employmentId(), List.of()).stream()
                    .map(a -> new ShareView(a.costCentreId(), a.projectCode(), a.basis(), a.pct(), a.amount()))
                    .toList();
            total = total.add(c.cost());
            allocated = shares.stream().map(ShareView::amount).reduce(allocated, BigDecimal::add);
            items.add(new EmployeeView(c.employmentId(), c.cost(), shares, notes.get(c.employmentId())));
        }
        return new RunAllocationView(run.id(), run.periodMonth(), items.size(), total, allocated, items);
    }

    /** The narrowest rule for the employee: own employment, else org unit, else the legal entity. */
    private static RuleRow ruleFor(List<RuleRow> rules, CostRow c) {
        RuleRow le = null;
        RuleRow org = null;
        for (RuleRow r : rules) {
            if (r.employmentId() != null) {
                if (r.employmentId().equals(c.employmentId())) {
                    return r;
                }
            } else if (r.orgUnitId() != null) {
                if (Objects.equals(r.orgUnitId(), c.orgUnitId())) {
                    org = r;
                }
            } else {
                le = r;
            }
        }
        return org != null ? org : le;
    }

    // ============================================================================================ helpers

    private boolean can(String permission, UUID legalEntityId) {
        return authz.can(permission, new AuthorizationTarget.LegalEntity(legalEntityId));
    }

    private boolean employmentVisible(UUID employmentId, String permission) {
        return projections.profile(employmentId).filter(p -> can(permission, p.legalEntityId())).isPresent();
    }

    private static LocalDate month(LocalDate month) {
        if (month == null) {
            throw ApiException.unprocessable("month-required", "The month is required");
        }
        return month.withDayOfMonth(1);
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    private static int requireVersion(Integer version) {
        if (version == null) {
            throw ApiException.unprocessable("version-required", "The version read is required to change it");
        }
        return version;
    }

    private static ApiException stale() {
        return ApiException.conflict("stale-version", "The rule was changed by someone else; reload it");
    }

    private static RuleView view(RuleRow r) {
        return new RuleView(r.id(), r.legalEntityId(), r.orgUnitId(), r.employmentId(), r.basis(),
                r.splits().stream().map(t -> new SplitInput(t.costCentreId(), t.projectCode(), t.weight())).toList(),
                r.validFrom(), r.validTo(), r.note(), r.version());
    }

    private static HoursView view(HoursRow h) {
        return new HoursView(h.id(), h.employmentId(), h.periodMonth(), h.costCentreId(), h.projectCode(), h.hours(),
                h.source());
    }
}
