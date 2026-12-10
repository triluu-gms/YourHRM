package vn.yourhrm.saas.internal.application.golive;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.saas.internal.domain.golive.LoadStep;
import vn.yourhrm.saas.internal.infra.SaasTransactional;
import vn.yourhrm.saas.internal.infra.golive.GoLiveStore;
import vn.yourhrm.saas.internal.infra.golive.GoLiveStore.ControlTotal;
import vn.yourhrm.saas.internal.infra.golive.GoLiveStore.Note;
import vn.yourhrm.saas.internal.infra.golive.GoLiveStore.Plan;
import vn.yourhrm.saas.internal.infra.golive.GoLiveStore.ReconciliationRun;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.onboarding.GoLiveReadiness;
import vn.yourhrm.shared.common.onboarding.OpeningBalanceCompleteness;
import vn.yourhrm.shared.common.onboarding.OpeningBalanceImports;
import vn.yourhrm.shared.common.onboarding.OpeningBalanceImports.ImportTypeInfo;
import vn.yourhrm.shared.common.onboarding.OpeningBalanceImports.JobInfo;
import vn.yourhrm.shared.common.onboarding.OpeningBalanceImports.ReconciliationLine;
import vn.yourhrm.shared.common.onboarding.OpeningBalanceLoadGate;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * The go-live onboarding programme of a tenant (EP-SAAS-09, process P9; BR-SAAS-069..072, 088, 089; ADR-0037):
 * <ul>
 *   <li>the template catalogue in P9 order (US-SAAS-059): the import types the owner modules registered on Core's
 *       engine, with their status for a legal entity;</li>
 *   <li>the cut-over plan per legal entity (US-SAAS-060): go-live month G, balances as at G − 1 day, tax-year start,
 *       OPEN / LOCKED, and the checklist;</li>
 *   <li>the onboarding dashboard (US-SAAS-061/062) and the load gate Core calls ({@link OpeningBalanceLoadGate}): a
 *       template is loaded only after the earlier P9 steps, as of G, while the plan is open;</li>
 *   <li>the go-live blockers (US-SAAS-063): every pre-go-live month of the tax year (BR-SAAS-089), unmapped columns,
 *       jobs not committed, mandatory steps not done;</li>
 *   <li>the customer's control totals (US-SAAS-064) and the reconciliation report (US-SAAS-065): Core's per-job
 *       reconciliation plus the customer's totals, tolerance 0; every difference needs an explanation;</li>
 *   <li>the frozen reconciliation run signed by HR/C&amp;B and by finance, two different people (US-SAAS-066, DB CHECK);
 *       a REGULAR payroll run of the legal entity is submitted only after it ({@link GoLiveReadiness}).</li>
 * </ul>
 * SaaS never reads another schema: Core, Payroll come in through the shared onboarding SPIs.
 */
@Service
public class GoLiveService implements OpeningBalanceLoadGate, GoLiveReadiness {

    static final Set<String> TERMINAL_FAILED = Set.of("CANCELLED", "FAILED", "ROLLED_BACK");
    static final Set<String> COMMITTED = Set.of("COMMITTED", "PURGED");
    static final String OPENING = "OPENING_BALANCE";

    // ---------------------------------------------------------------------------------------------- views

    public record PlanRequest(UUID legalEntityId, LocalDate goLiveMonth, List<String> skippedSteps,
            BigDecimal comparisonTolerance, String note) {
    }

    public record PlanView(UUID id, UUID legalEntityId, String legalEntityCode, LocalDate goLiveMonth,
            LocalDate cutoffDate, LocalDate taxYearStart, int taxYear, String status, List<String> skippedSteps,
            BigDecimal comparisonTolerance, String note, Instant lockedAt, UUID lockedByRunId, String lockedByRunNo,
            LocalDate lockedPeriodMonth, boolean signedOff) {
    }

    /** One template of the catalogue; {@code latestJob} only when a legal entity is given. */
    public record TemplateView(String step, int stepNo, String stepNameVi, String stepNameEn, String importType,
            boolean anchor, boolean registered, String ownerModule, String nameVi, String nameEn,
            String templateVersion, List<String> dependsOn, List<String> controlChecks, String templateUrlVi,
            String templateUrlEn, JobInfo latestJob) {
    }

    public record TypeStatus(String importType, boolean registered, JobInfo latestJob) {
    }

    /** {@code status}: DONE, SKIPPED, NOT_REQUIRED, IN_PROGRESS or NOT_STARTED. */
    public record StepView(String step, int stepNo, String nameVi, String nameEn, boolean required, boolean skippable,
            String status, boolean mayLoad, List<TypeStatus> importTypes) {
    }

    public record Blocker(String code, String subject, String messageVi, String messageEn, List<String> details) {
    }

    public record ChecklistItem(String code, String labelVi, String labelEn, boolean done) {
    }

    public record Dashboard(PlanView plan, List<StepView> steps, List<Blocker> blockers, List<ChecklistItem> checklist,
            boolean readyForSignOff) {
    }

    public record ControlTotalRequest(String source, String metric, String grainKey, BigDecimal value) {
    }

    /**
     * A line of the reconciliation report. {@code source} CONTROL_SHEET (Core's per-job check of the template's control
     * sheet) or CUSTOMER_TOTAL (US-SAAS-064); {@code status} MATCHED, EXPLAINED or UNEXPLAINED.
     */
    public record ReportLine(String key, String source, String importType, String checkCode, String grainKey,
            BigDecimal controlValue, BigDecimal importedValue, BigDecimal difference, BigDecimal tolerance,
            String status, String explanation) {
    }

    public record Report(PlanView plan, List<ReportLine> lines, int differenceCount, int unexplainedCount,
            List<Blocker> blockers, String sha256) {
    }

    public record NoteRequest(String key, String grainKey, String explanation) {
    }

    public record RunView(UUID id, int runNo, String status, String linesSha256, int lineCount, int differenceCount,
            int unexplainedCount, int blockerCount, UUID hrSignedBy, Instant hrSignedAt, UUID financeSignedBy,
            Instant financeSignedAt, Instant createdAt, UUID createdBy, Object lines) {
    }

    // ------------------------------------------------------------------------------------------- wiring

    private final GoLiveStore store;
    private final ObjectProvider<OpeningBalanceImports> imports;
    private final ObjectProvider<OpeningBalanceCompleteness> completeness;
    private final AuthorizationService authz;
    private final JsonMapper json;

    GoLiveService(GoLiveStore store, ObjectProvider<OpeningBalanceImports> imports,
            ObjectProvider<OpeningBalanceCompleteness> completeness, AuthorizationService authz, JsonMapper json) {
        this.store = store;
        this.imports = imports;
        this.completeness = completeness;
        this.authz = authz;
        this.json = json;
    }

    // -------------------------------------------------------------------------------- catalogue (059)

    /** The template catalogue in P9 order; with a legal entity, the latest job of each type for it. */
    @SaasTransactional(readOnly = true)
    public List<TemplateView> catalogue(UUID legalEntityId) {
        if (legalEntityId != null) {
            requireScope(SaasPermissions.GOLIVE_VIEW, legalEntityId);
        }
        Map<String, ImportTypeInfo> types = types();
        List<JobInfo> jobs = legalEntityId == null ? List.of() : imports().jobs(legalEntityId);
        List<TemplateView> out = new ArrayList<>();
        for (LoadStep s : LoadStep.values()) {
            for (String code : s.importTypes()) {
                out.add(template(s.name(), s.ordinal() + 1, s.nameVi(), s.nameEn(), code, code.equals(s.anchor()),
                        types.get(code), latest(jobs, code, s == LoadStep.ORG ? null : OPENING)));
            }
        }
        out.add(template("COMPARISON", 0, "So sánh bảng lương (tùy chọn)", "Payroll comparison (optional)",
                LoadStep.LEGACY_PAYROLL, true, types.get(LoadStep.LEGACY_PAYROLL),
                latest(jobs, LoadStep.LEGACY_PAYROLL, null)));
        return out;
    }

    private static TemplateView template(String step, int no, String vi, String en, String code, boolean anchor,
            ImportTypeInfo t, JobInfo latest) {
        String url = "/api/v1/core/imports/types/" + code + "/template?lang=";
        return new TemplateView(step, no, vi, en, code, anchor, t != null, t == null ? null : t.ownerModule(),
                t == null ? null : t.nameVi(), t == null ? null : t.nameEn(), t == null ? null : t.templateVersion(),
                t == null ? List.of() : t.dependsOn(), t == null ? List.of() : t.controlChecks(),
                t == null ? null : url + "vi", t == null ? null : url + "en", latest);
    }

    // ------------------------------------------------------------------------------------ plans (060)

    @SaasTransactional(readOnly = true)
    public List<PlanView> plans() {
        return store.plans().stream().filter(p -> authz.can(SaasPermissions.GOLIVE_VIEW,
                new AuthorizationTarget.LegalEntity(p.legalEntityId()))).map(this::view).toList();
    }

    @SaasTransactional(readOnly = true)
    public PlanView plan(UUID id) {
        return view(visible(id, SaasPermissions.GOLIVE_VIEW, false));
    }

    @SaasTransactional
    public PlanView create(PlanRequest r) {
        if (r == null || r.legalEntityId() == null || r.goLiveMonth() == null) {
            throw ApiException.unprocessable("plan-fields-required", "The legal entity and the go-live month are"
                    + " required");
        }
        requireScope(SaasPermissions.GOLIVE_UPDATE, r.legalEntityId());
        String code = imports().legalEntityCode(r.legalEntityId())
                .orElseThrow(() -> ApiException.notFound("Legal entity", r.legalEntityId()));
        if (store.planOf(r.legalEntityId(), false).isPresent()) {
            throw ApiException.conflict("plan-exists", "The legal entity already has a go-live plan");
        }
        try {
            UUID id = store.insertPlan(r.legalEntityId(), code, r.goLiveMonth().withDayOfMonth(1),
                    skipped(r.skippedSteps()), tolerance(r.comparisonTolerance()), text(r.note()));
            return view(store.plan(id, false).orElseThrow());
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("plan-exists", "The legal entity already has a go-live plan");
        }
    }

    /** Changes an OPEN plan; the go-live month stays fixed once an opening balance was committed as of it. */
    @SaasTransactional
    public PlanView update(UUID id, PlanRequest r) {
        Plan p = visible(id, SaasPermissions.GOLIVE_UPDATE, true);
        requireOpen(p);
        LocalDate g = r.goLiveMonth() == null ? p.goLiveMonth() : r.goLiveMonth().withDayOfMonth(1);
        if (!g.equals(p.goLiveMonth()) && imports().jobs(p.legalEntityId()).stream()
                .anyMatch(j -> OPENING.equals(j.mode()) && COMMITTED.contains(j.status()))) {
            throw ApiException.conflict("go-live-month-in-use", "Opening balances are already committed as of "
                    + p.goLiveMonth() + ": roll them back before moving the go-live month");
        }
        store.updatePlan(id, g, r.skippedSteps() == null ? p.skippedSteps() : skipped(r.skippedSteps()),
                r.comparisonTolerance() == null ? p.comparisonTolerance() : tolerance(r.comparisonTolerance()),
                r.note() == null ? p.note() : text(r.note()));
        return view(store.plan(id, false).orElseThrow());
    }

    // ------------------------------------------------------------------------------- dashboard (061..063)

    @SaasTransactional(readOnly = true)
    public Dashboard dashboard(UUID id) {
        Plan p = visible(id, SaasPermissions.GOLIVE_VIEW, false);
        List<JobInfo> jobs = imports().jobs(p.legalEntityId());
        Map<String, ImportTypeInfo> types = types();
        Map<LoadStep, String> status = stepStatus(p, jobs);
        List<StepView> steps = new ArrayList<>();
        boolean earlierOk = true;
        for (LoadStep s : LoadStep.values()) {
            List<TypeStatus> ts = s.importTypes().stream().map(c -> new TypeStatus(c, types.containsKey(c),
                    latest(jobs, c, s == LoadStep.ORG ? null : OPENING))).toList();
            steps.add(new StepView(s.name(), s.ordinal() + 1, s.nameVi(), s.nameEn(), s.required(p.goLiveMonth()),
                    s.skippable(), status.get(s), earlierOk && !p.locked(), ts));
            earlierOk &= satisfied(status.get(s));
        }
        List<Blocker> blockers = blockers(p, jobs, status);
        boolean signed = store.signed(p.id());
        List<ChecklistItem> checklist = List.of(
                new ChecklistItem("PLAN", "Đã chốt tháng go-live", "Go-live month agreed", true),
                new ChecklistItem("LOADS", "Đã nạp đủ các mẫu theo thứ tự", "Templates loaded in order",
                        status.values().stream().allMatch(GoLiveService::satisfied)),
                new ChecklistItem("TAX_YEAR", "Đủ các tháng của năm tính thuế trước go-live",
                        "Every pre-go-live month of the tax year",
                        blockers.stream().noneMatch(b -> "MISSING_MONTHS".equals(b.code()))),
                new ChecklistItem("SIGNED_OFF", "Đối soát đã được HR/C&B và tài chính ký",
                        "Reconciliation signed by HR/C&B and finance", signed),
                new ChecklistItem("LOCKED", "Kỳ lương thường đầu tiên đã duyệt (khóa số dư)",
                        "First regular run approved (balances locked)", p.locked()));
        return new Dashboard(view(p), steps, blockers, checklist, blockers.isEmpty() && !p.locked());
    }

    private Map<LoadStep, String> stepStatus(Plan p, List<JobInfo> jobs) {
        Map<LoadStep, String> out = new EnumMap<>(LoadStep.class);
        for (LoadStep s : LoadStep.values()) {
            String mode = s == LoadStep.ORG ? null : OPENING;
            boolean done = jobs.stream().anyMatch(j -> j.importType().equals(s.anchor()) && COMMITTED.contains(j.status())
                    && (mode == null || mode.equals(j.mode())));
            if (!done && s == LoadStep.ORG) {
                done = imports().hasOrgUnits(p.legalEntityId());
            }
            String st;
            if (done) {
                st = "DONE";
            } else if (!s.required(p.goLiveMonth())) {
                st = "NOT_REQUIRED";
            } else if (s.skippable() && p.skippedSteps().contains(s.name())) {
                st = "SKIPPED";
            } else if (jobs.stream().anyMatch(j -> s.importTypes().contains(j.importType())
                    && !TERMINAL_FAILED.contains(j.status()) && !COMMITTED.contains(j.status()))) {
                st = "IN_PROGRESS";
            } else {
                st = "NOT_STARTED";
            }
            out.put(s, st);
        }
        return out;
    }

    private static boolean satisfied(String status) {
        return "DONE".equals(status) || "SKIPPED".equals(status) || "NOT_REQUIRED".equals(status);
    }

    private List<Blocker> blockers(Plan p, List<JobInfo> jobs, Map<LoadStep, String> status) {
        List<Blocker> out = new ArrayList<>();
        status.forEach((s, st) -> {
            if (!satisfied(st)) {
                out.add(new Blocker("STEP_NOT_DONE", s.name(), "Chưa nạp xong bước " + s.nameVi(),
                        "Step not loaded: " + s.nameEn(), List.of(s.anchor())));
            }
        });
        for (LoadStep s : LoadStep.values()) {
            for (String code : s.importTypes()) {
                JobInfo j = latest(jobs, code, OPENING);
                if (j == null) {
                    continue;
                }
                if (j.unmappedColumns() > 0) {
                    out.add(new Blocker("UNMAPPED_COLUMNS", code, j.unmappedColumns()
                            + " cột ngoài mẫu chưa được ánh xạ", j.unmappedColumns()
                            + " column(s) outside the template not mapped", List.of(j.jobId().toString())));
                }
                if (!COMMITTED.contains(j.status())) {
                    out.add(new Blocker("JOB_NOT_COMMITTED", code, "Lần import mới nhất chưa được commit ("
                            + j.status() + ")", "The latest import is not committed (" + j.status() + ")",
                            List.of(j.jobId().toString())));
                }
            }
        }
        // BR-SAAS-089: every month of the tax year before go-live, per employee
        OpeningBalanceCompleteness c = completeness.getIfAvailable();
        if (c != null && p.goLiveMonth().getMonthValue() > 1) {
            for (OpeningBalanceCompleteness.MissingMonths m : c.missingMonths(p.legalEntityId(), p.goLiveMonth())) {
                out.add(new Blocker("MISSING_MONTHS", m.employeeNo(), "Thiếu số liệu lũy kế các tháng "
                        + String.join(", ", m.months()), "Year-to-date months missing: " + String.join(", ",
                        m.months()), m.months()));
            }
        }
        return out;
    }

    // ----------------------------------------------------------------------------- control totals (064)

    @SaasTransactional(readOnly = true)
    public List<ControlTotal> controlTotals(UUID id) {
        return store.controlTotals(visible(id, SaasPermissions.GOLIVE_VIEW, false).id());
    }

    /** Replaces / adds the given totals (a null value deletes that metric × grain). */
    @SaasTransactional
    public List<ControlTotal> putControlTotals(UUID id, List<ControlTotalRequest> totals) {
        Plan p = visible(id, SaasPermissions.GOLIVE_UPDATE, true);
        requireOpen(p);
        for (ControlTotalRequest t : totals == null ? List.<ControlTotalRequest>of() : totals) {
            String metric = t.metric() == null ? "" : t.metric().strip().toUpperCase(Locale.ROOT);
            if (!metric.matches("^[A-Z][A-Z0-9_]{1,39}$")) {
                throw ApiException.unprocessable("invalid-metric", "Metric '" + t.metric() + "' is not a check code");
            }
            String grain = t.grainKey() == null || t.grainKey().isBlank() ? "ALL" : t.grainKey().strip();
            if (t.value() == null) {
                store.deleteControlTotal(p.id(), metric, grain);
                continue;
            }
            String source = t.source() == null ? "OTHER" : t.source().strip().toUpperCase(Locale.ROOT);
            if (!Set.of("LEGACY_PAYROLL", "VSS_C12", "PIT_05KK", "LEAVE_REPORT", "LOAN_REGISTER", "OTHER")
                    .contains(source)) {
                throw ApiException.unprocessable("invalid-source", "Source is LEGACY_PAYROLL, VSS_C12, PIT_05KK,"
                        + " LEAVE_REPORT, LOAN_REGISTER or OTHER");
            }
            store.upsertControlTotal(p.id(), p.legalEntityId(), source, metric, grain, t.value());
        }
        return store.controlTotals(p.id());
    }

    // --------------------------------------------------------------------------- reconciliation (065/066)

    @SaasTransactional(readOnly = true)
    public Report report(UUID id) {
        return build(visible(id, SaasPermissions.GOLIVE_VIEW, false));
    }

    @SaasTransactional
    public Report explain(UUID id, NoteRequest r) {
        Plan p = visible(id, SaasPermissions.GOLIVE_UPDATE, true);
        requireOpen(p);
        if (r == null || r.key() == null || r.grainKey() == null || text(r.explanation()) == null) {
            throw ApiException.unprocessable("explanation-required", "The line (key, grain) and an explanation are"
                    + " required");
        }
        store.upsertNote(p.id(), p.legalEntityId(), r.key().strip(), r.grainKey().strip(), text(r.explanation()));
        return build(p);
    }

    /**
     * The report: (1) Core's per-job lines of the latest opening-balance job of every P9 template (control sheet vs
     * staged / committed); (2) each customer control total vs the imported value of the same check code and grain.
     * Imported = committed value when the job is committed, else the staged value. Tolerance 0 VND / 0.0 days on the
     * customer totals ({@code [high-uncertainty]}: per-metric rounding, month boundary and carried-over leave rules are
     * not specified, US-SAAS-065); Core's own tolerance on its lines. A difference is explained by a waiver in Core or
     * a note here.
     */
    private Report build(Plan p) {
        List<JobInfo> jobs = imports().jobs(p.legalEntityId());
        Map<String, JobInfo> latestByType = new LinkedHashMap<>();
        for (LoadStep s : LoadStep.values()) {
            for (String code : s.importTypes()) {
                JobInfo j = latest(jobs, code, OPENING);
                if (j != null) {
                    latestByType.put(code, j);
                }
            }
        }
        List<ReconciliationLine> core = imports().reconciliation(latestByType.values().stream()
                .map(JobInfo::jobId).toList());
        Map<String, String> notes = new HashMap<>();
        for (Note n : store.notes(p.id())) {
            notes.put(n.checkCode() + "|" + n.grainKey(), n.explanation());
        }
        List<ReportLine> lines = new ArrayList<>();
        Map<String, BigDecimal> imported = new HashMap<>();
        for (ReconciliationLine l : core) {
            boolean committed = COMMITTED.contains(latestByType.get(l.importType()).status());
            BigDecimal value = committed && l.committedValue() != null ? l.committedValue() : l.stagedValue();
            if (value != null) {
                imported.merge(l.checkCode() + "|" + l.grainKey(), value, BigDecimal::add);
            }
            String key = "IMPORT:" + l.importType() + ":" + l.checkCode();
            BigDecimal tol = l.tolerance() == null ? BigDecimal.ZERO : l.tolerance();
            String explanation = "WAIVED".equals(l.status()) ? l.waiverReason() : notes.get(key + "|" + l.grainKey());
            lines.add(line(key, "CONTROL_SHEET", l.importType(), l.checkCode(), l.grainKey(), l.controlValue(), value,
                    tol, explanation));
        }
        for (ControlTotal t : store.controlTotals(p.id())) {
            String key = "CONTROL:" + t.metric();
            lines.add(line(key, "CUSTOMER_TOTAL", null, t.metric(), t.grainKey(), t.value(),
                    imported.get(t.metric() + "|" + t.grainKey()), BigDecimal.ZERO,
                    notes.get(key + "|" + t.grainKey())));
        }
        List<Blocker> blockers = blockers(p, jobs, stepStatus(p, jobs));
        int differences = (int) lines.stream().filter(l -> !"MATCHED".equals(l.status())).count();
        int unexplained = (int) lines.stream().filter(l -> "UNEXPLAINED".equals(l.status())).count();
        String sha = sha256(json.writeValueAsString(Map.of("lines", lines, "blockers", blockers)));
        return new Report(view(p), lines, differences, unexplained, blockers, sha);
    }

    private static ReportLine line(String key, String source, String type, String check, String grain,
            BigDecimal control, BigDecimal value, BigDecimal tolerance, String explanation) {
        BigDecimal diff = control == null || value == null ? null : value.subtract(control);
        boolean matched = diff != null && diff.abs().compareTo(tolerance) <= 0;
        String status = matched ? "MATCHED" : explanation != null ? "EXPLAINED" : "UNEXPLAINED";
        return new ReportLine(key, source, type, check, grain, control, value, diff, tolerance, status,
                matched ? null : explanation);
    }

    @SaasTransactional(readOnly = true)
    public List<RunView> runs(UUID id) {
        Plan p = visible(id, SaasPermissions.GOLIVE_VIEW, false);
        return store.runs(p.id()).stream().map(r -> runView(r, false)).toList();
    }

    @SaasTransactional(readOnly = true)
    public RunView run(UUID id, UUID runId) {
        Plan p = visible(id, SaasPermissions.GOLIVE_VIEW, false);
        ReconciliationRun r = store.run(runId, false).filter(x -> x.cutoverId().equals(p.id()))
                .orElseThrow(() -> ApiException.notFound("Reconciliation run", runId));
        return runView(r, true);
    }

    /** Freezes the current report as a new reconciliation run; earlier runs are superseded (re-sign needed). */
    @SaasTransactional
    public RunView freeze(UUID id) {
        Plan p = visible(id, SaasPermissions.GOLIVE_UPDATE, true);
        requireOpen(p);
        Report rep = build(p);
        UUID runId = store.insertRun(p.id(), p.legalEntityId(), json.writeValueAsString(Map.of("lines", rep.lines(),
                        "blockers", rep.blockers())), rep.sha256(), rep.lines().size(), rep.differenceCount(),
                rep.unexplainedCount(), rep.blockers().size());
        return runView(store.run(runId, false).orElseThrow(), true);
    }

    /**
     * One signature on the latest run ({@code role} HR or FINANCE). The run must still match the current data (the
     * sign-off is pinned to one frozen run), be clean (no unexplained difference, no blocker) and the two signatures
     * come from two different people (DB CHECK {@code golive_reconciliation_run_two_people_ck}).
     */
    @SaasTransactional
    public RunView sign(UUID id, UUID runId, String role) {
        Plan p = visible(id, SaasPermissions.GOLIVE_SIGNOFF, true);
        requireOpen(p);
        String r = role == null ? "" : role.strip().toUpperCase(Locale.ROOT);
        if (!Set.of("HR", "FINANCE").contains(r)) {
            throw ApiException.unprocessable("invalid-role", "The signing role is HR or FINANCE");
        }
        ReconciliationRun run = store.run(runId, true).filter(x -> x.cutoverId().equals(p.id()))
                .orElseThrow(() -> ApiException.notFound("Reconciliation run", runId));
        if (!"PENDING".equals(run.status())) {
            throw ApiException.conflict("run-not-pending", "The reconciliation run is " + run.status());
        }
        if (run.unexplainedCount() > 0 || run.blockerCount() > 0) {
            throw ApiException.conflict("reconciliation-open", run.unexplainedCount() + " unexplained difference(s)"
                    + " and " + run.blockerCount() + " blocker(s): fix or explain them and freeze a new run");
        }
        if (!build(p).sha256().equals(run.linesSha256())) {
            throw ApiException.conflict("reconciliation-changed", "The data changed since the run was frozen:"
                    + " freeze a new run and sign that one");
        }
        UUID me = TenantContext.current().userAccountId();
        if (("HR".equals(r) ? run.hrSignedBy() : run.financeSignedBy()) != null) {
            throw ApiException.conflict("already-signed", r + " has already signed this run");
        }
        if (me != null && me.equals("HR".equals(r) ? run.financeSignedBy() : run.hrSignedBy())) {
            throw ApiException.conflict("second-signer-required", "HR/C&B and finance sign as two different people");
        }
        try {
            store.sign(runId, r);
        } catch (DataIntegrityViolationException e) {
            throw ApiException.conflict("second-signer-required", "HR/C&B and finance sign as two different people");
        }
        return runView(store.run(runId, false).orElseThrow(), false);
    }

    private RunView runView(ReconciliationRun r, boolean withLines) {
        return new RunView(r.id(), r.runNo(), r.status(), r.linesSha256(), r.lineCount(), r.differenceCount(),
                r.unexplainedCount(), r.blockerCount(), r.hrSignedBy(), r.hrSignedAt(), r.financeSignedBy(),
                r.financeSignedAt(), r.createdAt(), r.createdBy(),
                withLines ? json.readValue(r.linesJson(), Map.class) : null);
    }

    // ------------------------------------------------------------------------- gate (Core) and readiness

    @Override
    @SaasTransactional(readOnly = true)
    public void check(String stage, UUID legalEntityId, String importType, LocalDate asOfDate) {
        if (legalEntityId == null) {
            if (store.anyLocked()) {
                throw ApiException.conflict("opening-balance-locked", "A legal entity of the tenant has gone live:"
                        + " load opening balances per legal entity, or correct them with an adjustment batch");
            }
            return;
        }
        Optional<Plan> plan = store.planOf(legalEntityId, false);
        if (plan.isEmpty()) {
            return;
        }
        Plan p = plan.get();
        if (p.locked()) {
            throw ApiException.conflict("opening-balance-locked", "Opening balances of " + p.legalEntityCode()
                    + " are locked since the regular run " + p.lockedByRunNo() + " was approved: use an adjustment"
                    + " batch");
        }
        if ("ROLLBACK".equals(stage)) {
            return;
        }
        if (asOfDate != null && !asOfDate.equals(p.goLiveMonth())) {
            throw ApiException.unprocessable("as-of-not-go-live", "Opening balances of " + p.legalEntityCode()
                    + " are loaded as of the go-live date " + p.goLiveMonth() + " (balances as at " + p.cutoffDate()
                    + ")");
        }
        Optional<LoadStep> step = LoadStep.of(importType);
        if (step.isEmpty()) {
            return;
        }
        Map<LoadStep, String> status = stepStatus(p, imports().jobs(legalEntityId));
        for (LoadStep earlier : LoadStep.values()) {
            if (earlier.ordinal() >= step.get().ordinal()) {
                break;
            }
            if (!satisfied(status.get(earlier))) {
                throw ApiException.conflict("load-order", "Load " + earlier.anchor() + " (" + earlier.nameEn()
                        + ") first: the go-live load order is org, employee master, salary history, SI history,"
                        + " year to date, leave, loans");
            }
        }
    }

    @Override
    @SaasTransactional(readOnly = true)
    public Optional<String> regularRunBlocker(UUID legalEntityId, LocalDate periodMonth) {
        Optional<Plan> plan = store.planOf(legalEntityId, false);
        if (plan.isEmpty() || plan.get().locked()) {
            return Optional.empty();
        }
        Plan p = plan.get();
        if (periodMonth.isBefore(p.goLiveMonth())) {
            return Optional.of("The legal entity goes live in " + p.goLiveMonth() + "; earlier months are opening"
                    + " balances");
        }
        if (!store.signed(p.id())) {
            return Optional.of("The go-live reconciliation of " + p.legalEntityCode() + " is not signed off by HR/C&B"
                    + " and finance (BR-SAAS-072/089)");
        }
        return Optional.empty();
    }

    // ------------------------------------------------------------------------------------------ helpers

    Plan visible(UUID id, String permission, boolean forUpdate) {
        Plan p = store.plan(id, forUpdate).orElseThrow(() -> ApiException.notFound("Go-live plan", id));
        if (!authz.can(permission, new AuthorizationTarget.LegalEntity(p.legalEntityId()))) {
            throw ApiException.notFound("Go-live plan", id);
        }
        return p;
    }

    PlanView view(Plan p) {
        return new PlanView(p.id(), p.legalEntityId(), p.legalEntityCode(), p.goLiveMonth(), p.cutoffDate(),
                p.taxYearStart(), p.taxYearStart().getYear(), p.status(), p.skippedSteps(), p.comparisonTolerance(),
                p.note(), p.lockedAt(), p.lockedByRunId(), p.lockedByRunNo(), p.lockedPeriodMonth(),
                store.signed(p.id()));
    }

    static void requireOpen(Plan p) {
        if (p.locked()) {
            throw ApiException.conflict("cutover-locked", "The go-live plan of " + p.legalEntityCode()
                    + " is locked: corrections go through adjustment batches");
        }
    }

    private void requireScope(String permission, UUID legalEntityId) {
        if (!authz.can(permission, new AuthorizationTarget.LegalEntity(legalEntityId))) {
            throw ApiException.notFound("Legal entity", legalEntityId);
        }
    }

    OpeningBalanceImports imports() {
        OpeningBalanceImports i = imports.getIfAvailable();
        if (i == null) {
            throw ApiException.conflict("import-engine-unavailable", "The import engine is not available");
        }
        return i;
    }

    private Map<String, ImportTypeInfo> types() {
        Map<String, ImportTypeInfo> out = new HashMap<>();
        imports().types().forEach(t -> out.put(t.code(), t));
        return out;
    }

    /** The newest job of a type, failed / cancelled / rolled-back ones ignored; {@code mode} null = any mode. */
    static JobInfo latest(List<JobInfo> jobs, String type, String mode) {
        return jobs.stream().filter(j -> j.importType().equals(type) && (mode == null || mode.equals(j.mode()))
                && !TERMINAL_FAILED.contains(j.status())).findFirst().orElse(null);
    }

    private static List<String> skipped(List<String> steps) {
        List<String> out = new ArrayList<>();
        for (String s : steps == null ? List.<String>of() : steps) {
            LoadStep step;
            try {
                step = LoadStep.valueOf(s.strip().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw ApiException.unprocessable("invalid-step", "Unknown load step " + s);
            }
            if (!step.skippable()) {
                throw ApiException.unprocessable("step-not-skippable", "Step " + step + " cannot be skipped");
            }
            if (!out.contains(step.name())) {
                out.add(step.name());
            }
        }
        return out;
    }

    private static BigDecimal tolerance(BigDecimal t) {
        if (t == null) {
            return BigDecimal.ZERO;
        }
        if (t.signum() < 0) {
            throw ApiException.unprocessable("invalid-tolerance", "The tolerance is zero or more");
        }
        return t;
    }

    private static String text(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
