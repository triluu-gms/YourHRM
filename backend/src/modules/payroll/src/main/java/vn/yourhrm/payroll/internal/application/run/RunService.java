package vn.yourhrm.payroll.internal.application.run;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.PayMasking;
import vn.yourhrm.payroll.internal.application.closeblock.CloseBlockPolicy;
import vn.yourhrm.payroll.internal.application.runscope.RunScopePolicy;
import vn.yourhrm.payroll.internal.infra.run.ResultArchiveStore;
import vn.yourhrm.payroll.api.PayrollRuns;
import vn.yourhrm.payroll.internal.domain.calc.KernelCodes;
import vn.yourhrm.payroll.internal.domain.component.ComponentType;
import vn.yourhrm.payroll.internal.domain.run.PopulationFilter;
import vn.yourhrm.payroll.internal.domain.run.RunChecks;
import vn.yourhrm.payroll.internal.infra.component.ComponentStore;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore;
import vn.yourhrm.payroll.internal.domain.run.RunLifecycle;
import vn.yourhrm.payroll.internal.domain.run.RunResults;
import vn.yourhrm.payroll.internal.domain.run.RunTypes;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.paygroup.PayGroupStore;
import vn.yourhrm.payroll.internal.infra.paygroup.PayGroupStore.GroupRow;
import vn.yourhrm.payroll.internal.infra.paygroup.PayGroupStore.PeriodRow;
import vn.yourhrm.payroll.internal.infra.run.RunStore;
import vn.yourhrm.payroll.internal.infra.run.RunStore.AttVersion;
import vn.yourhrm.payroll.internal.infra.run.RunStore.EmployeeRow;
import vn.yourhrm.payroll.internal.infra.run.RunStore.RunRow;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Payroll runs (EP-PAY-04): creation (US-PAY-027), reading, the exception report (US-PAY-031/033), the change report
 * (US-PAY-032), cancellation and deletion (D3), payment and closing (US-PAY-040) and the replay of the sealed snapshots
 * (US-PAY-041). Calculation is {@link RunCalculator}, submission / approval / unlock {@link RunApprovalService}.
 * Everything is scoped by the run's legal entity; outside the scope a run looks unknown (404).
 */
@Service
public class RunService implements PayrollRuns {

    static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");

    public record CreateRequest(UUID payGroupId, UUID payPeriodId, String runType, String subtypeCode,
            String pitMonthMode, UUID finalSettlementId, PopulationRequest population, List<String> components) {
    }

    /**
     * US-PAY-084: the chosen employees of an off-cycle / bonus / correction run: employments picked or imported as a
     * list of employee numbers, org units, worker / employee categories (all optional, combined with AND).
     */
    public record PopulationRequest(List<UUID> employmentIds, List<String> employeeNos, List<UUID> orgUnitIds,
            List<String> workerCategoryCodes, List<String> employeeCategoryCodes) {
    }

    /** The population of an off-cycle run as set: the run, and the imported employee numbers that matched none. */
    public record PopulationView(RunView run, List<String> unknownEmployeeNos) {
    }

    public record AttendanceView(UUID attPeriodId, UUID attResultId, int resultVersion, String scope, String kind,
            UUID employmentId, String holdStatus, UUID attHoldId, Instant holdAcquiredAt, Instant holdReleasedAt,
            String releaseReason, Instant lockedConfirmedAt, Instant supersededAt) {
    }

    public record Totals(Integer headcount, BigDecimal gross, BigDecimal net, BigDecimal pit, BigDecimal siEmployee,
            BigDecimal siEmployer, BigDecimal employerCost) {
    }

    public record RunView(UUID id, String runNo, UUID payGroupId, UUID payPeriodId, UUID legalEntityId,
            LocalDate periodMonth, String runType, String subtypeCode, String status, String calcMode,
            String calcPhase, int calcSeq, Instant calcStartedAt, Instant calcFinishedAt, String calcError,
            Integer chunkCount, int chunksDone, String pitMonthMode, LocalDate taxMonth, LocalDate paymentDate,
            UUID configSnapshotId, UUID legalPackId, Long legalPackVersion, String codeVersion,
            Instant peopleWatermark, Instant inputCutoffAt, boolean stale, String staleReason, boolean inputsChanged,
            UUID workflowInstanceId, int approvalVersion, Instant submittedAt, UUID submittedBy, Instant approvedAt,
            UUID approvedBy, Instant rejectedAt, Instant cancelledAt, String cancelReason, Instant paidAt,
            Instant closedAt, int unlockSeq, Instant unlockedAt, UUID finalSettlementId, Totals totals,
            List<AttendanceView> attendance, int version, Map<String, Object> population,
            List<String> enabledComponents) {
    }

    public record EmployeeView(UUID employmentId, String employeeNo, String fullName, UUID personId, UUID orgUnitId,
            int chunkNo, int calcSeq, String status, String payBasis, BigDecimal gross, BigDecimal taxable,
            BigDecimal siEmployee, BigDecimal siEmployer, BigDecimal pit, BigDecimal deductions, BigDecimal net,
            BigDecimal employerCost, List<Map<String, Object>> exceptions, String resultSha256) {
    }

    public record LineView(String componentCode, String componentName, String componentType, int lineSeq,
            String segmentKey, LocalDate segmentFrom, LocalDate segmentTo, BigDecimal quantity, BigDecimal rate,
            BigDecimal amount, BigDecimal amountUnrounded, BigDecimal taxable, BigDecimal exempt, String kind,
            String detail, LocalDate retroOfPeriod) {
    }

    public record EmployeeDetail(EmployeeView employee, List<LineView> lines, List<Map<String, Object>> contributions,
            Map<String, Object> sources) {
    }

    public record ExceptionRow(UUID employmentId, String employeeNo, String fullName, String code, String severity,
            String message) {
    }

    /** The exception report: run-level findings, then employee findings; {@code blocking} = submit is refused. */
    public record ExceptionReport(UUID runId, String status, boolean blocking, List<RunChecks.Finding> run,
            List<ExceptionRow> employees, Map<String, Integer> byCode) {
    }

    public record ChangeView(UUID employmentId, String employeeNo, String fullName, int calcSeq, int previousCalcSeq,
            String kind, String componentCode, BigDecimal previous, BigDecimal current, BigDecimal delta) {
    }

    public record ReproductionRow(UUID employmentId, String employeeNo, String storedSha256, String replayedSha256,
            boolean matched, String error) {
    }

    /** US-PAY-041: every sealed snapshot recalculated now; matched = same result hash as stored. */
    public record Reproduction(UUID runId, int checked, int matched, List<ReproductionRow> mismatches) {
    }

    private final RunStore store;
    private final PayGroupStore groups;
    private final RunSupport support;
    private final RunSettings settings;
    private final RunHolds holds;
    private final AuthorizationService authz;
    private final RunAccess access;
    private final PayMasking masking;
    private final ResultArchiveStore archive;
    private final TransactionTemplate tx;
    private final ProjectionStore projections;
    private final ComponentStore componentStore;

    private final vn.yourhrm.payroll.internal.infra.retro.RetroStore retro;
    // Dev2 pay-p2: run scope / simulation (BR-PAY-073) and close blockers (BR-PAY-080)
    private final RunScopePolicy scopes;
    private final CloseBlockPolicy closeBlocks;

    RunService(RunStore store, PayGroupStore groups, RunSupport support, RunSettings settings, RunHolds holds,
            AuthorizationService authz, RunAccess access, PayMasking masking, ResultArchiveStore archive,
            ProjectionStore projections, ComponentStore componentStore,
            vn.yourhrm.payroll.internal.infra.retro.RetroStore retro, RunScopePolicy scopes,
            CloseBlockPolicy closeBlocks,
            @Qualifier(PayDb.TX) PlatformTransactionManager payTransactionManager) {
        this.scopes = scopes;
        this.closeBlocks = closeBlocks;
        this.masking = masking;
        this.archive = archive;
        this.retro = retro;
        this.projections = projections;
        this.componentStore = componentStore;
        this.store = store;
        this.groups = groups;
        this.support = support;
        this.settings = settings;
        this.holds = holds;
        this.authz = authz;
        this.access = access;
        this.tx = new TransactionTemplate(payTransactionManager);
    }

    RunRow visible(UUID id, String permission, boolean lock) {
        return access.visible(id, permission, lock);
    }

    // ============================================================================================ US-PAY-027

    @PayTransactional
    public RunView create(CreateRequest req) {
        return create(req, false);
    }

    /**
     * Creates a run; {@code simulation} (Dev2 pay-p2, BR-PAY-073, called by {@code RunScopeService} which then records
     * the scope): the run does not count as the live run of the period and is numbered {@code ...-SIM<n>}.
     */
    @PayTransactional
    public RunView create(CreateRequest req, boolean simulation) {
        if (req == null || req.payGroupId() == null || req.payPeriodId() == null || req.runType() == null) {
            throw ApiException.unprocessable("run-fields-required", "The pay group, pay period and run type are"
                    + " required");
        }
        String type = req.runType().strip().toUpperCase(Locale.ROOT);
        if (!RunTypes.known(type)) {
            throw ApiException.unprocessable("invalid-run-type", "Unknown run type " + req.runType());
        }
        String subtype = req.subtypeCode() == null || req.subtypeCode().isBlank() ? null
                : req.subtypeCode().strip().toUpperCase(Locale.ROOT);
        if (subtype != null && !RunTypes.subtypeAllowed(type, subtype)) {
            throw ApiException.unprocessable("invalid-run-subtype", "A " + type + " run has no subtype " + subtype);
        }
        GroupRow group = groups.group(req.payGroupId())
                .filter(g -> access.can(PayrollPermissions.RUN_UPDATE, g.spec().legalEntityId(), g.id()))
                .orElseThrow(() -> ApiException.notFound("pay group", req.payGroupId()));
        PeriodRow period = groups.period(req.payGroupId(), req.payPeriodId())
                .orElseThrow(() -> ApiException.notFound("pay period", req.payPeriodId()));
        UUID le = group.spec().legalEntityId();
        if (!simulation && (RunTypes.REGULAR.equals(type) || RunTypes.COMPARISON.equals(type))
                && !scopes.live(store.liveRuns(period.id(), type)).isEmpty()) {
            throw ApiException.conflict("run-exists", "The period already has a " + type + " run; correct it with a"
                    + " recalculation, an unlock or a CORRECTION run");
        }
        if (RunTypes.FINAL_SETTLEMENT.equals(type)) {
            if (req.finalSettlementId() == null || store.settlementEmployment(req.finalSettlementId(), le).isEmpty()) {
                throw ApiException.unprocessable("final-settlement-required", "A FINAL_SETTLEMENT run needs the final"
                        + " settlement of the legal entity");
            }
        }
        String mode = req.pitMonthMode() == null ? "PAYMENT_MONTH" : req.pitMonthMode().strip()
                .toUpperCase(Locale.ROOT);
        if (!"PAYMENT_MONTH".equals(mode) && !"ACCRUAL_MONTH".equals(mode)) {
            throw ApiException.unprocessable("invalid-pit-month-mode", "The PIT month mode is PAYMENT_MONTH or"
                    + " ACCRUAL_MONTH");
        }
        LocalDate taxMonth = ("ACCRUAL_MONTH".equals(mode) || period.payDate() == null ? period.periodMonth()
                : period.payDate()).withDayOfMonth(1);
        Chosen chosen = chosen(type, le, req.population(), req.components());
        String runNo = "%s-%s-%s-%s%d".formatted(group.spec().code(),
                period.periodMonth().toString().substring(0, 7).replace("-", ""), type, simulation ? "SIM" : "",
                store.countRuns(period.id(), type) + 1);
        UUID id = store.insert(new RunStore.NewRun(runNo, group.id(), period.id(), le, period.periodMonth(), type,
                subtype, mode, taxMonth, period.payDate(), req.finalSettlementId(), chosen.filter().toMap(),
                chosen.components()));
        RunRow run = store.run(id, false).orElseThrow();
        if (!simulation) {
            support.published(run, RunLifecycle.DRAFT, null, null);
        }
        return view(run);
    }

    /** The validated population and enabled components of a run (US-PAY-084, decision P14-01). */
    record Chosen(PopulationFilter filter, List<String> components, List<String> unknownEmployeeNos) {
    }

    private Chosen chosen(String type, UUID le, PopulationRequest p, List<String> components) {
        boolean any = p != null || components != null && !components.isEmpty();
        if (!any) {
            return new Chosen(PopulationFilter.NONE, null, List.of());
        }
        if (!RunTypes.inputsOnly(type)) {
            throw ApiException.unprocessable("population-not-allowed", "Only OFFCYCLE, BONUS and CORRECTION runs"
                    + " choose their employees and components; a " + type + " run pays its whole population");
        }
        List<UUID> employments = new ArrayList<>();
        List<String> unknown = new ArrayList<>();
        if (p != null) {
            if (p.employmentIds() != null) {
                for (UUID e : p.employmentIds()) {
                    if (e != null && projections.profile(e).filter(x -> le.equals(x.legalEntityId())).isEmpty()) {
                        throw ApiException.unprocessable("population-employment-unknown", "Employment " + e
                                + " is not an employment of the run's legal entity");
                    }
                    employments.add(e);
                }
            }
            if (p.employeeNos() != null) {
                for (String no : p.employeeNos()) {
                    if (no == null || no.isBlank()) {
                        continue;
                    }
                    projections.employmentByNumber(le, no).ifPresentOrElse(employments::add,
                            () -> unknown.add(no.strip()));
                }
                if (employments.isEmpty() && !unknown.isEmpty()) {
                    throw ApiException.unprocessable("population-empty", "None of the " + unknown.size()
                            + " imported employee numbers is an employment of the legal entity");
                }
            }
        }
        PopulationFilter filter = p == null ? PopulationFilter.NONE : new PopulationFilter(employments,
                p.orgUnitIds(), p.workerCategoryCodes(), p.employeeCategoryCodes());
        List<String> codes = null;
        if (components != null && !components.isEmpty()) {
            Map<String, ComponentStore.ComponentRow> active = new java.util.HashMap<>();
            componentStore.components(null, "ACTIVE").forEach(c -> active.put(c.data().code(), c));
            java.util.LinkedHashSet<String> set = new java.util.LinkedHashSet<>();
            for (String c : components) {
                if (c == null || c.isBlank()) {
                    continue;
                }
                String code = c.strip().toUpperCase(Locale.ROOT);
                ComponentStore.ComponentRow row = active.get(code);
                if (row == null || row.system() || KernelCodes.isKernel(code)) {
                    throw ApiException.unprocessable("component-not-enabled", "Component " + code + " is not an"
                            + " ACTIVE component of the catalogue");
                }
                if (!List.of(ComponentType.EARNING, ComponentType.ALLOWANCE, ComponentType.DEDUCTION)
                        .contains(row.data().type())) {
                    throw ApiException.unprocessable("component-not-enabled", "Component " + code + " is a "
                            + row.data().type() + "; an off-cycle run pays earnings, allowances and deductions");
                }
                set.add(code);
            }
            codes = set.isEmpty() ? null : List.copyOf(set);
        }
        return new Chosen(filter, codes, List.copyOf(unknown));
    }

    /**
     * US-PAY-084: replaces the chosen employees and enabled components of an off-cycle / bonus / correction run that
     * is not submitted (a calculated run goes back to DRAFT and must be recalculated).
     */
    @PayTransactional
    public PopulationView population(UUID runId, PopulationRequest req, List<String> components) {
        RunRow run = visible(runId, PayrollPermissions.RUN_UPDATE, true);
        if (!RunTypes.inputsOnly(run.runType())) {
            throw ApiException.unprocessable("population-not-allowed", "Only OFFCYCLE, BONUS and CORRECTION runs"
                    + " choose their employees and components");
        }
        if (!RunLifecycle.CALCULABLE.contains(run.status())) {
            throw ApiException.conflict("run-not-open", "A " + run.status() + " run keeps its population");
        }
        if ("SNAPSHOTTING".equals(run.calcPhase()) || "CALCULATING".equals(run.calcPhase())) {
            throw ApiException.conflict("calculation-running", "The run is being calculated");
        }
        Chosen chosen = chosen(run.runType(), run.legalEntityId(), req, components);
        if (!RunLifecycle.DRAFT.equals(run.status())) {
            store.toDraft(runId);
        }
        store.population(runId, chosen.filter().toMap(), chosen.components());
        return new PopulationView(view(store.run(runId, false).orElseThrow()), chosen.unknownEmployeeNos());
    }

    // ============================================================================================ read

    @PayTransactional(readOnly = true)
    public RunView get(UUID id) {
        return view(visible(id, PayrollPermissions.RUN_VIEW, false));
    }

    @PayTransactional(readOnly = true)
    public List<RunView> list(UUID payGroupId, UUID payPeriodId, String status, String runType) {
        List<RunView> out = new ArrayList<>();
        for (RunRow r : store.runs(null, payGroupId, payPeriodId, status, runType, 500)) {
            if (access.can(PayrollPermissions.RUN_VIEW, r)) {
                out.add(view(r));
            }
        }
        return out;
    }

    @PayTransactional(readOnly = true)
    public List<EmployeeView> employees(UUID runId, String status) {
        RunRow run = visible(runId, PayrollPermissions.RUN_VIEW, false);
        boolean pay = masking.amountsVisible(PayrollPermissions.RUN_VIEW);
        List<EmployeeView> out = store.employees(runId, status).stream().map(e -> employee(e, pay)).toList();
        if (pay) {
            masking.recordRead(PayrollPermissions.RUN_VIEW, "payroll_run", runId, run.legalEntityId());
        }
        return out;
    }

    @PayTransactional(readOnly = true)
    @SuppressWarnings("unchecked")
    public EmployeeDetail employee(UUID runId, UUID employmentId) {
        RunRow run = visible(runId, PayrollPermissions.RUN_VIEW, false);
        EmployeeRow e = store.employee(runId, employmentId)
                .orElseThrow(() -> ApiException.notFound("run employee", employmentId));
        boolean pay = masking.amountsVisible(PayrollPermissions.RUN_VIEW);
        if (!pay) {
            // US-PAY-110: masked pay (PII_AND_PAY) - the employee and the lines without amounts or sources
            List<LineView> masked = resultLines(run, e.id()).stream()
                    .map(l -> new LineView(l.componentCode(), l.componentName(), l.componentType(), l.lineSeq(),
                            l.segmentKey(), l.segmentFrom(), l.segmentTo(), null, null, null, null, null, null, null,
                            null, retroOf(l.sourceRef() == null ? null
                                    : (String) support.read(l.sourceRef(), Map.class).get("detail"))))
                    .toList();
            return new EmployeeDetail(employee(e, false), masked, List.of(), Map.of());
        }
        masking.recordRead(PayrollPermissions.RUN_VIEW, "run_employee", e.id(), run.legalEntityId());
        List<LineView> lines = resultLines(run, e.id()).stream().map(l -> {
            Map<String, Object> src = l.sourceRef() == null ? Map.of() : support.read(l.sourceRef(), Map.class);
            return new LineView(l.componentCode(), l.componentName(), l.componentType(), l.lineSeq(), l.segmentKey(),
                    l.segmentFrom(), l.segmentTo(), l.qty(), l.rate(), l.amount(), l.amountUnrounded(), l.taxable(),
                    l.exempt(), (String) src.get("kind"), (String) src.get("detail"),
                    retroOf((String) src.get("detail")));
        }).toList();
        List<Map<String, Object>> contributions = e.contributionsJson() == null ? List.of()
                : support.read(e.contributionsJson(), List.class);
        Map<String, Object> sources = store.snapshot(e.inputSnapshotId(), run.periodMonth())
                .map(s -> RunSupport.header(support.payload(s.payload()))).orElse(Map.of());
        return new EmployeeDetail(employee(e), lines, contributions, sources);
    }

    /**
     * The result lines of a run employee: the live rows, or after 36 months (US-PAY-113, D-03) the archived copy once
     * the monthly partition is dropped; an archive that no longer matches its hash is refused (409).
     */
    private List<RunStore.LineRow> resultLines(RunRow run, UUID runEmployeeId) {
        List<RunStore.LineRow> live = store.lines(run.id(), run.periodMonth(), runEmployeeId);
        if (!live.isEmpty()) {
            return live;
        }
        Boolean intact = archive.intact(runEmployeeId, run.periodMonth());
        if (intact == null) {
            return live;
        }
        if (!intact) {
            throw ApiException.conflict("result-archive-corrupt", "The archived result lines of this employee no"
                    + " longer match their hash");
        }
        return archive.lines(runEmployeeId, run.periodMonth());
    }

    @PayTransactional(readOnly = true)
    public List<ChangeView> changes(UUID runId) {
        visible(runId, PayrollPermissions.RUN_VIEW, false);
        return store.changes(runId).stream().map(c -> new ChangeView(c.employmentId(), c.employeeNo(), c.fullName(),
                c.calcSeq(), c.previousCalcSeq(), c.kind(), c.componentCode(), c.previous(), c.current(), c.delta()))
                .toList();
    }

    // ============================================================================================ US-PAY-031/033

    @PayTransactional(readOnly = true)
    public ExceptionReport exceptions(UUID runId) {
        return report(visible(runId, PayrollPermissions.RUN_VIEW, false));
    }

    /** The exception report of a run (also the submit gate). */
    @SuppressWarnings("unchecked")
    ExceptionReport report(RunRow run) {
        PeriodRow period = groups.period(run.payPeriodId()).orElseThrow();
        Map<String, String> levels = levels(run, period);
        List<RunChecks.Finding> runFindings = new ArrayList<>();
        if ("FAILED".equals(run.calcPhase())) {
            add(runFindings, RunChecks.run("CALCULATION_FAILED", "The last calculation failed: " + run.calcError(),
                    levels));
        }
        boolean simulation = scopes.simulation(run.id());
        if (RunTypes.requiresAttendance(run.runType()) && !"FINAL".equals(run.calcMode()) && !simulation) {
            add(runFindings, RunChecks.run(RunChecks.ATTENDANCE_NOT_CLOSED, "The attendance of the period is not"
                    + " closed: the run is PROVISIONAL", levels));
        }
        if (run.stale() || store.staleAttVersions(run.id()) > 0) {
            add(runFindings, RunChecks.run(RunChecks.ATTENDANCE_STALE, "The attendance used is no longer the current"
                    + " version" + (run.staleReason() == null ? "" : " (" + run.staleReason() + ")"), levels));
        }
        if (!RunLifecycle.frozen(run.status())) {
            List<String> changed = store.changedSince(run.id(), run.payPeriodId(),
                    RunTypes.inputRunType(run.runType()), run.changeCut());
            if (run.inputsChanged() || !changed.isEmpty()) {
                add(runFindings, RunChecks.run(RunChecks.INPUTS_CHANGED, changed.size() + " People or input"
                        + " change(s) after the calculation: recalculate, or defer them to retro", levels));
            }
        }
        if (RunTypes.REGULAR.equals(run.runType()) && run.calcSeq() > 0) {
            Set<UUID> group = new HashSet<>();
            store.payGroupPopulation(run.payGroupId(), period.periodStart(), period.periodEnd())
                    .forEach(m -> group.add(m.employmentId()));
            Set<UUID> now = scopes.inScope(run, group);       // Dev2 pay-p2: a subset run is compared with its scope
            Set<UUID> calculated = new HashSet<>(store.resultSeqs(run.id()).keySet());
            Set<UUID> added = new HashSet<>(now);
            added.removeAll(calculated);
            Set<UUID> removed = new HashSet<>(calculated);
            removed.removeAll(now);
            if (!added.isEmpty() || !removed.isEmpty()) {
                add(runFindings, RunChecks.run(RunChecks.POPULATION_DIFFERENCE, added.size() + " employment(s) joined"
                        + " and " + removed.size() + " left the pay group since the calculation", levels));
            }
            runFindings.addAll(scopes.findings(run, group.size() - now.size(), levels));
        } else if (simulation) {
            runFindings.addAll(scopes.findings(run, 0, levels));
        }
        List<ExceptionRow> rows = new ArrayList<>();
        Map<String, Integer> byCode = new java.util.TreeMap<>();
        boolean blocking = runFindings.stream().anyMatch(f -> RunChecks.BLOCK.equals(f.severity()));
        for (EmployeeRow e : store.employees(run.id(), null)) {
            if ("ERROR".equals(e.status()) || "EXCEPTION".equals(e.status())) {
                blocking = true;
            }
            if (e.exceptionsJson() == null) {
                continue;
            }
            for (Map<String, Object> f : (List<Map<String, Object>>) support.read(e.exceptionsJson(), List.class)) {
                String code = String.valueOf(f.get("code"));
                rows.add(new ExceptionRow(e.employmentId(), e.employeeNo(), e.fullName(), code,
                        String.valueOf(f.get("severity")), (String) f.get("message")));
                byCode.merge(code.contains(":") ? code.substring(0, code.indexOf(':')) : code, 1, Integer::sum);
            }
        }
        return new ExceptionReport(run.id(), run.status(), blocking, runFindings, rows, byCode);
    }

    Map<String, String> levels(RunRow run, PeriodRow period) {
        return settings.levels(run.legalEntityId(), period.periodEnd());
    }

    private static void add(List<RunChecks.Finding> out, RunChecks.Finding f) {
        if (f != null) {
            out.add(f);
        }
    }

    /** US-PAY-032: the People / input changes known now stay out of the run and become retro. */
    @PayTransactional
    public RunView deferInputChanges(UUID runId) {
        RunRow run = visible(runId, PayrollPermissions.RUN_UPDATE, true);
        if (!RunLifecycle.CALCULATED.equals(run.status()) && !RunLifecycle.DRAFT.equals(run.status())) {
            throw ApiException.conflict("run-not-open", "Only a DRAFT or CALCULATED run takes changes");
        }
        store.deferInputChanges(runId);
        return view(store.run(runId, false).orElseThrow());
    }

    // ============================================================================================ US-PAY-041

    @PayTransactional(readOnly = true)
    public Reproduction reproduce(UUID runId) {
        RunRow run = visible(runId, PayrollPermissions.RUN_VIEW, false);
        PeriodRow period = groups.period(run.payPeriodId()).orElseThrow();
        List<ReproductionRow> mismatches = new ArrayList<>();
        int checked = 0;
        int matched = 0;
        for (EmployeeRow e : store.employees(runId, null)) {
            checked++;
            Optional<RunStore.Snapshot> snap = store.snapshot(e.inputSnapshotId(), run.periodMonth());
            if (snap.isEmpty()) {
                mismatches.add(new ReproductionRow(e.employmentId(), e.employeeNo(), e.resultSha256(), null, false,
                        "snapshot-missing"));
                continue;
            }
            if (!snap.get().sha256().equals(vn.yourhrm.payroll.internal.domain.component.CanonicalJson.sha256Hex(
                    vn.yourhrm.payroll.internal.domain.component.CanonicalJson.write(
                            vn.yourhrm.payroll.internal.domain.component.CanonicalJson.normalise(
                                    support.payload(snap.get().payload())))))) {
                mismatches.add(new ReproductionRow(e.employmentId(), e.employeeNo(), e.resultSha256(), null, false,
                        "snapshot-hash-mismatch"));
                continue;
            }
            RunSupport.Evaluation ev = support.evaluate(support.payload(snap.get().payload()), period.periodStart());
            String replayed = ev.failed() ? null : RunResults.sha256(ev.result());
            boolean same = java.util.Objects.equals(replayed, e.resultSha256());
            if (same) {
                matched++;
            } else {
                mismatches.add(new ReproductionRow(e.employmentId(), e.employeeNo(), e.resultSha256(), replayed,
                        false, ev.failed() ? ev.errorCode() : null));
            }
        }
        return new Reproduction(runId, checked, matched, mismatches);
    }

    // ============================================================================================ D3

    /** US-PAY-086: the origin month of a retro line ({@code RETRO:yyyy-MM}) for the payslip detail. */
    static LocalDate retroOf(String detail) {
        return detail != null && detail.startsWith("RETRO:") && detail.length() >= 13
                ? LocalDate.parse(detail.substring(6, 13) + "-01") : null;
    }

    /** Cancels a run that was never approved (DRAFT, CALCULATED or REJECTED), releasing any hold first. */
    public RunView cancel(UUID runId, String reason) {
        if (reason == null || reason.isBlank()) {
            throw ApiException.unprocessable("cancel-reason-required", "A reason is required to cancel a run");
        }
        RunRow run = tx.execute(s -> visible(runId, PayrollPermissions.RUN_UPDATE, false));
        if (!RunLifecycle.allowed(run.status(), RunLifecycle.CANCELLED) || run.approvedAt() != null
                || run.unlockSeq() > 0) {
            throw ApiException.conflict("run-not-cancellable", "A " + run.status() + " run cannot be cancelled");
        }
        holds.release(run, "CANCELLED");
        return tx.execute(s -> {
            RunRow locked = visible(runId, PayrollPermissions.RUN_UPDATE, true);
            if (!RunLifecycle.allowed(locked.status(), RunLifecycle.CANCELLED)) {
                throw ApiException.conflict("run-not-cancellable", "A " + locked.status() + " run cannot be"
                        + " cancelled");
            }
            retro.release(runId);
            store.cancelled(runId, reason.strip());
            RunRow after = store.run(runId, false).orElseThrow();
            support.published(after, RunLifecycle.CANCELLED, locked.status(), null);
            return view(after);
        });
    }

    /** Deletes a never-approved DRAFT run. */
    @PayTransactional
    public void delete(UUID runId) {
        RunRow run = visible(runId, PayrollPermissions.RUN_UPDATE, true);
        if (!RunLifecycle.DRAFT.equals(run.status()) || run.approvedAt() != null || run.unlockSeq() > 0) {
            throw ApiException.conflict("run-not-deletable", "Only a never-approved DRAFT run can be deleted");
        }
        if ("SNAPSHOTTING".equals(run.calcPhase()) || "CALCULATING".equals(run.calcPhase())) {
            throw ApiException.conflict("calculation-running", "The run is being calculated");
        }
        retro.release(runId);
        store.delete(runId);
    }

    // ============================================================================================ US-PAY-040

    @PayTransactional
    public RunView markPaid(UUID runId, LocalDate paidOn) {
        RunRow run = visible(runId, PayrollPermissions.RUN_PAY, true);
        if (!RunLifecycle.APPROVED.equals(run.status())) {
            throw ApiException.conflict("run-not-approved", "Only an APPROVED run can be marked paid");
        }
        OffsetDateTime at = paidOn == null ? OffsetDateTime.now()
                : paidOn.atStartOfDay(VN).toOffsetDateTime();
        if (at.toInstant().isBefore(run.approvedAt().minusSeconds(86400))) {
            throw ApiException.unprocessable("paid-before-approval", "The payment date is before the approval");
        }
        store.paid(runId, at);
        RunRow after = store.run(runId, false).orElseThrow();
        support.published(after, RunLifecycle.PAID, RunLifecycle.APPROVED, null);
        return view(after);
    }

    @PayTransactional
    public RunView close(UUID runId) {
        RunRow run = visible(runId, PayrollPermissions.RUN_PAY, true);
        if (!RunLifecycle.PAID.equals(run.status())) {
            throw ApiException.conflict("run-not-paid", "Only a PAID run can be closed");
        }
        closeBlocks.enforce(run);                              // Dev2 pay-p2: configurable close blockers (BR-PAY-080)
        store.closed(runId);
        RunRow after = store.run(runId, false).orElseThrow();
        support.published(after, RunLifecycle.CLOSED, RunLifecycle.PAID, null);
        return view(after);
    }

    // ============================================================================================ PayrollRuns api

    @Override
    @PayTransactional(readOnly = true)
    public Optional<RunInfo> run(UUID runId) {
        return store.run(runId, false).map(RunService::info);
    }

    @Override
    @PayTransactional(readOnly = true)
    public List<RunInfo> approvedRuns(UUID legalEntityId, LocalDate periodMonth) {
        return store.approvedRuns(legalEntityId, periodMonth.withDayOfMonth(1)).stream().map(RunService::info)
                .toList();
    }

    static RunInfo info(RunRow r) {
        return new RunInfo(r.id(), r.runNo(), r.legalEntityId(), r.payGroupId(), r.payPeriodId(), r.periodMonth(),
                r.taxMonth(), r.runType(), r.subtypeCode(), r.status(), r.headcount(), r.approvedAt(), r.paidAt());
    }

    // ============================================================================================ views

    RunView view(RunRow r) {
        List<AttendanceView> att = store.attVersions(r.id(), false).stream().map(RunService::attendance).toList();
        return new RunView(r.id(), r.runNo(), r.payGroupId(), r.payPeriodId(), r.legalEntityId(), r.periodMonth(),
                r.runType(), r.subtypeCode(), r.status(), r.calcMode(), r.calcPhase(), r.calcSeq(), r.calcStartedAt(),
                r.calcFinishedAt(), r.calcError(), r.chunkCount(), r.chunksDone(), r.pitMonthMode(), r.taxMonth(),
                r.paymentDate(), r.configSnapshotId(), r.legalPackId(), r.legalPackVersion(), r.codeVersion(),
                r.peopleWatermark(), r.inputCutoffAt(), r.stale(), r.staleReason(), r.inputsChanged(),
                r.workflowInstanceId(), r.approvalVersion(), r.submittedAt(), r.submittedBy(), r.approvedAt(),
                r.approvedBy(), r.rejectedAt(), r.cancelledAt(), r.cancelReason(), r.paidAt(), r.closedAt(),
                r.unlockSeq(), r.unlockedAt(), r.finalSettlementId(),
                totals(r), att, r.version(), population(r), r.enabledComponents());
    }

    /** The run totals; amounts null when the caller's mask level hides pay (US-PAY-110). */
    private Totals totals(RunRow r) {
        if (!masking.amountsVisible(PayrollPermissions.RUN_VIEW)) {
            return new Totals(r.headcount(), null, null, null, null, null, null);
        }
        return new Totals(r.headcount(), r.grossTotal(), r.netTotal(), r.pitTotal(), r.siEeTotal(), r.siErTotal(),
                r.employerCostTotal());
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> population(RunRow r) {
        return r.populationFilterJson() == null ? null : support.read(r.populationFilterJson(), Map.class);
    }

    /** The population filter of the run (none for REGULAR / COMPARISON / FINAL_SETTLEMENT). */
    PopulationFilter filter(RunRow r) {
        return PopulationFilter.fromMap(population(r));
    }

    static AttendanceView attendance(AttVersion v) {
        return new AttendanceView(v.attPeriodId(), v.attResultId(), v.resultVersion(), v.scope(), v.kind(),
                v.employmentId(), v.holdStatus(), v.attHoldId(), v.acquiredAt(), v.releasedAt(), v.releaseReason(),
                v.lockedConfirmedAt(), v.supersededAt());
    }

    EmployeeView employee(EmployeeRow e) {
        return employee(e, true);
    }

    /** {@code pay} false: the amounts are masked (null) for a caller whose mask level hides pay (US-PAY-110). */
    @SuppressWarnings("unchecked")
    EmployeeView employee(EmployeeRow e, boolean pay) {
        List<Map<String, Object>> x = e.exceptionsJson() == null ? List.of()
                : support.read(e.exceptionsJson(), List.class);
        return new EmployeeView(e.employmentId(), e.employeeNo(), e.fullName(), e.personId(), e.orgUnitId(),
                e.chunkNo(), e.calcSeq(), e.status(), e.payBasis(), PayMasking.amount(pay, e.gross()),
                PayMasking.amount(pay, e.taxable()), PayMasking.amount(pay, e.siEe()),
                PayMasking.amount(pay, e.siEr()), PayMasking.amount(pay, e.pit()),
                PayMasking.amount(pay, e.deductions()), PayMasking.amount(pay, e.net()),
                PayMasking.amount(pay, e.employerCost()), pay ? x : List.of(), e.resultSha256());
    }

}
