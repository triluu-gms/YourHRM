package vn.yourhrm.recruitment.internal.plan;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;
import vn.yourhrm.core.api.Settings;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.recruitment.api.StaffingPlanApproved;
import vn.yourhrm.recruitment.internal.infra.RecTransactional;
import vn.yourhrm.recruitment.internal.plan.PlanStore.LineRow;
import vn.yourhrm.recruitment.internal.plan.PlanStore.LineValues;
import vn.yourhrm.recruitment.internal.plan.PlanStore.PlanRow;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.auth.api.ScopePredicate;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.workflow.api.WorkflowService;
import vn.yourhrm.shared.workflow.api.WorkflowService.StartRequest;
import vn.yourhrm.shared.workflow.api.WorkflowService.StartResult;

/**
 * Staffing plans (P-REC-01, BR-REC-001..006): versions per legal entity and plan code with lines per org unit ×
 * position; pre-fill of actual HC/FTE from People (C11); budget cost from Payroll's band midpoint × FTE + on-cost
 * (C16, editable); approval through Core ({@code rec.PLAN}); an approved version is read-only (DDL guard) and a
 * revision is a new version with a reason; on approval the previous version is superseded and the approved FTE goes
 * to Core (P7, as {@code rec.StaffingPlanApproved} until Core has a position-write API); lines on retired or moved org
 * units are flagged and block the next approval until remapped.
 */
@Service
public class PlanService {

    static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");
    static final Set<String> COST_BASES = Set.of("BAND_MIDPOINT", "REFERENCE_POINT", "MANUAL");
    /** Remap states that block approval (BR-REC-006). */
    static final Set<String> NEEDS_REMAP = Set.of("ORG_UNIT_RETIRED", "ORG_UNIT_MOVED", "POSITION_RETIRED");
    /** Key of a plan line without a Core position (employees with no position in the pre-fill). */
    public static final String UNPOSITIONED_REF = "UNPOSITIONED";

    public record CreatePlan(UUID legalEntityId, String planCode, String name, LocalDate periodStart,
            LocalDate periodEnd, String currencyCode) {
    }

    public record UpdatePlan(String name, LocalDate periodStart, LocalDate periodEnd) {
    }

    /**
     * A line as the planner gives it. Without {@code budgetCostMonth} the cost is proposed from the band
     * ({@code costBasis} BAND_MIDPOINT); with it the basis is MANUAL unless REFERENCE_POINT is given.
     */
    public record LineInput(UUID orgUnitId, UUID positionId, String proposedPositionRef, UUID jobTitleId,
            UUID gradeId, Integer plannedHc, BigDecimal plannedFte, Integer plannedHires, Integer plannedExits,
            BigDecimal budgetCostMonth, BigDecimal onCostRate, String costBasis) {
    }

    /** A line; cost fields are null unless the caller holds {@code rec.plan.cost_view}. */
    public record LineView(UUID id, UUID orgUnitId, UUID positionId, String proposedPositionRef, UUID jobTitleId,
            UUID gradeId, Integer actualHcAtStart, BigDecimal actualFteAtStart, int plannedHc, BigDecimal plannedFte,
            int plannedHires, int plannedExits, BigDecimal budgetCostMonth, BigDecimal budgetCostPeriod,
            BigDecimal onCostRate, String costBasis, String coreSyncStatus, String remapStatus, int version) {
    }

    public record PlanView(UUID id, UUID legalEntityId, String planCode, String name, LocalDate periodStart,
            LocalDate periodEnd, int planVersion, UUID previousVersionId, String changeReason, String currencyCode,
            String status, UUID workflowInstanceId, Instant submittedAt, Instant approvedAt, Instant supersededAt,
            boolean costVisible, int totalPlannedHc, BigDecimal totalPlannedFte, BigDecimal totalCostPeriod,
            int version, List<LineView> lines, List<PlanWarning> warnings) {
    }

    /**
     * A non-blocking warning on a plan version. {@code on-cost-rate-zero} (D-rec-dev1-04, BR-REC-003): the tenant /
     * legal-entity setting {@code rec.plan_on_cost_rate} is 0 ({@code settingZero}) or lines carry an on-cost rate of
     * 0 ({@code lineIds}), so the budget leaves out the employer's SI/HI/UI share without anyone noticing.
     */
    public record PlanWarning(String code, String message, boolean settingZero, List<UUID> lineIds) {
    }

    static final String WARNING_ON_COST_ZERO = "on-cost-rate-zero";

    public record PrefillResult(boolean actualsAvailable, int linesCreated, int linesUpdated) {
    }

    private final PlanStore store;
    private final ActualHeadcount actuals;
    private final SalaryBands bands;
    private final Settings settings;
    private final AuthorizationService authz;
    private final WorkflowService workflow;
    private final PlanningOutbox outbox;
    private final AuditLog audit;

    public PlanService(PlanStore store, ActualHeadcount actuals, SalaryBands bands, Settings settings,
            AuthorizationService authz, WorkflowService workflow, PlanningOutbox outbox, AuditLog audit) {
        this.store = store;
        this.actuals = actuals;
        this.bands = bands;
        this.settings = settings;
        this.authz = authz;
        this.workflow = workflow;
        this.outbox = outbox;
        this.audit = audit;
    }

    static LocalDate today() {
        return LocalDate.now(VN);
    }

    // ============================================================================================ queries

    @RecTransactional(readOnly = true)
    public List<PlanView> list(UUID legalEntityId, String status) {
        ScopePredicate scope = authz.scopeFor(RecruitmentPermissions.PLAN_VIEW, today());
        return store.list(scope, legalEntityId, status).stream()
                .map(p -> view(p, List.of(), false, defaultOnCost(p))).toList();
    }

    @RecTransactional(readOnly = true)
    public PlanView get(UUID id) {
        PlanRow p = visible(id, RecruitmentPermissions.PLAN_VIEW);
        boolean cost = costVisible(p);
        if (cost) {
            audit.record(new BusinessAction("VIEW_COST", "rec", "staffing_plan", p.id(), p.legalEntityId(),
                    Map.of("planCode", p.planCode(), "planVersion", String.valueOf(p.planVersion()))));
        }
        return view(p, store.lines(id), cost, defaultOnCost(p));
    }

    @RecTransactional(readOnly = true)
    public List<PlanView> versions(UUID id) {
        PlanRow p = visible(id, RecruitmentPermissions.PLAN_VIEW);
        BigDecimal onCost = defaultOnCost(p);
        return store.versions(p.legalEntityId(), p.planCode()).stream().map(v -> view(v, List.of(), false, onCost))
                .toList();
    }

    // ============================================================================================ commands

    @RecTransactional
    public PlanView create(CreatePlan c) {
        if (c.legalEntityId() == null || blank(c.planCode()) || blank(c.name()) || c.periodStart() == null
                || c.periodEnd() == null) {
            throw ApiException.unprocessable("plan-incomplete",
                    "Legal entity, plan code, name and period are required");
        }
        checkPeriod(c.periodStart(), c.periodEnd());
        requireOn(RecruitmentPermissions.PLAN_UPDATE, c.legalEntityId());
        if (!store.versions(c.legalEntityId(), c.planCode().strip()).isEmpty()) {
            throw ApiException.conflict("plan-code-exists",
                    "Plan " + c.planCode() + " exists for the legal entity: revise it to make a new version");
        }
        UUID id = store.insertPlan(c.legalEntityId(), c.planCode().strip(), c.name().strip(), c.periodStart(),
                c.periodEnd(), 1, null, null, c.currencyCode() == null ? "VND" : c.currencyCode());
        return get(id);
    }

    @RecTransactional
    public PlanView update(UUID id, UpdatePlan u) {
        PlanRow p = editable(id);
        LocalDate s = u.periodStart() == null ? p.periodStart() : u.periodStart();
        LocalDate e = u.periodEnd() == null ? p.periodEnd() : u.periodEnd();
        checkPeriod(s, e);
        store.updateHeader(id, blank(u.name()) ? p.name() : u.name().strip(), s, e);
        if (!s.equals(p.periodStart()) || !e.equals(p.periodEnd())) {
            for (LineRow l : store.lines(id)) {   // the period cost follows the period
                store.updateLine(l.id(), values(l, l.budgetCostMonth(), PlanCost.period(l.budgetCostMonth(), s, e)));
            }
        }
        return get(id);
    }

    @RecTransactional
    public void delete(UUID id) {
        PlanRow p = visibleForUpdate(id);
        if (!"DRAFT".equals(p.status())) {
            throw ApiException.conflict("plan-not-draft", "Only a DRAFT plan version can be deleted");
        }
        store.deletePlan(id);
    }

    /** BR-REC-004: a revision of the current APPROVED version, as a new DRAFT version with the lines copied. */
    @RecTransactional
    public PlanView revise(UUID id, String changeReason) {
        PlanRow p = visibleForUpdate(id);
        if (blank(changeReason)) {
            throw ApiException.unprocessable("change-reason-required", "Say why the approved plan is revised");
        }
        if (!"APPROVED".equals(p.status())) {
            throw ApiException.conflict("plan-not-approved", "Only the approved version can be revised");
        }
        List<PlanRow> all = store.versions(p.legalEntityId(), p.planCode());
        Optional<PlanRow> open = all.stream()
                .filter(v -> Set.of("DRAFT", "RETURNED", "PENDING_APPROVAL").contains(v.status())).findFirst();
        if (open.isPresent()) {
            throw new ApiException(HttpStatus.CONFLICT, "plan-revision-open",
                    "Version " + open.get().planVersion() + " of the plan is already being revised",
                    Map.of("planId", open.get().id()));
        }
        int next = all.stream().mapToInt(PlanRow::planVersion).max().orElse(0) + 1;
        UUID newId = store.insertPlan(p.legalEntityId(), p.planCode(), p.name(), p.periodStart(), p.periodEnd(),
                next, p.id(), changeReason.strip(), p.currencyCode());
        for (LineRow l : store.lines(id)) {
            store.insertLine(newId, values(l, l.budgetCostMonth(), l.budgetCostPeriod()));
            if (!"OK".equals(l.remapStatus())) {   // the remap flag follows the line (BR-REC-006)
                store.lines(newId).stream().filter(n -> sameCell(n, l)).findFirst()
                        .ifPresent(n -> store.setRemapStatus(n.id(), l.remapStatus()));
            }
        }
        return get(newId);
    }

    /**
     * BR-REC-002: actual HC / FTE per org unit × position on the period start, read from People. Existing lines get
     * the actuals; missing cells become new lines planned at the actual level (the planner edits them afterwards).
     */
    @RecTransactional
    public PrefillResult prefill(UUID id) {
        PlanRow p = editable(id);
        ActualHeadcount.Result r = actuals.count(p.legalEntityId(), p.periodStart());
        if (!r.available()) {
            return new PrefillResult(false, 0, 0);
        }
        Map<ActualHeadcount.Cell, LineRow> existing = new HashMap<>();
        for (LineRow l : store.lines(id)) {
            existing.put(new ActualHeadcount.Cell(l.orgUnitId(),
                    l.positionId()), l);
        }
        int created = 0;
        int updated = 0;
        BigDecimal onCost = defaultOnCost(p);
        for (Map.Entry<ActualHeadcount.Cell, ActualHeadcount.Count> e : r.cells().entrySet()) {
            ActualHeadcount.Cell cell = e.getKey();
            ActualHeadcount.Count n = e.getValue();
            LineRow l = existing.get(cell);
            if (l != null) {
                store.updateLine(l.id(), new LineValues(l.orgUnitId(), l.positionId(), l.proposedPositionRef(),
                        l.jobTitleId(), l.gradeId(), n.hc(), n.fte(), l.plannedHc(), l.plannedFte(), l.plannedHires(),
                        l.plannedExits(), l.budgetCostMonth(), l.budgetCostPeriod(), l.onCostRate(), l.costBasis()));
                updated++;
            } else {
                store.insertLine(id, new LineValues(cell.orgUnitId(), cell.positionId(),
                        cell.positionId() == null ? UNPOSITIONED_REF : null, null, null, n.hc(), n.fte(), n.hc(),
                        n.fte(), 0, 0, BigDecimal.ZERO, BigDecimal.ZERO, onCost, "MANUAL"));
                created++;
            }
        }
        return new PrefillResult(true, created, updated);
    }

    @RecTransactional
    public LineView addLine(UUID planId, LineInput in) {
        PlanRow p = editable(planId);
        LineValues v = resolve(p, in, null);
        try {
            UUID id = store.insertLine(planId, v);
            return lineView(store.line(id).orElseThrow(), costVisible(p));
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("plan-line-exists",
                    "The plan already has a line for this org unit and position");
        }
    }

    @RecTransactional
    public LineView updateLine(UUID planId, UUID lineId, LineInput in) {
        PlanRow p = editable(planId);
        LineRow l = store.line(lineId).filter(x -> x.planId().equals(planId))
                .orElseThrow(() -> ApiException.notFound("Plan line", lineId));
        LineValues v = resolve(p, in, l);
        try {
            store.updateLine(lineId, v);
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("plan-line-exists",
                    "The plan already has a line for this org unit and position");
        }
        if (NEEDS_REMAP.contains(l.remapStatus())
                && (!Objects.equals(v.orgUnitId(), l.orgUnitId()) || !Objects.equals(v.positionId(), l.positionId()))) {
            store.setRemapStatus(lineId, "REMAPPED");
        }
        return lineView(store.line(lineId).orElseThrow(), costVisible(p));
    }

    /** BR-REC-006: the planner confirms a flagged line (kept as it is, e.g. the unit was moved on purpose). */
    @RecTransactional
    public LineView confirmRemap(UUID planId, UUID lineId) {
        PlanRow p = editable(planId);
        LineRow l = store.line(lineId).filter(x -> x.planId().equals(planId))
                .orElseThrow(() -> ApiException.notFound("Plan line", lineId));
        if (NEEDS_REMAP.contains(l.remapStatus())) {
            if ("ORG_UNIT_RETIRED".equals(l.remapStatus()) || "POSITION_RETIRED".equals(l.remapStatus())) {
                throw ApiException.unprocessable("remap-required",
                        "The org unit or position is retired: move the line to an active one or delete it");
            }
            store.setRemapStatus(lineId, "REMAPPED");
        }
        return lineView(store.line(lineId).orElseThrow(), costVisible(p));
    }

    @RecTransactional
    public void deleteLine(UUID planId, UUID lineId) {
        editable(planId);
        store.line(lineId).filter(x -> x.planId().equals(planId))
                .orElseThrow(() -> ApiException.notFound("Plan line", lineId));
        store.deleteLine(lineId);
    }

    /** BR-REC-004: submit through Core's workflow ({@code rec.PLAN}). */
    @RecTransactional
    public PlanView submit(UUID id) {
        PlanRow p = editable(id);
        List<LineRow> lines = store.lines(id);
        if (lines.isEmpty()) {
            throw ApiException.unprocessable("plan-empty", "A plan needs at least one line");
        }
        List<UUID> flagged = lines.stream().filter(l -> NEEDS_REMAP.contains(l.remapStatus())).map(LineRow::id)
                .toList();
        if (!flagged.isEmpty()) {
            throw ApiException.unprocessable("plan-lines-need-remap",
                    "Lines on retired or moved org units / positions must be remapped first",
                    Map.of("lineIds", flagged));
        }
        if (p.workflowInstanceId() != null && "RETURNED".equals(p.status())) {
            workflow.cancelByOwner(p.workflowInstanceId(), "Resubmitted after changes");
        }
        int totalHc = lines.stream().mapToInt(LineRow::plannedHc).sum();
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("planCode", p.planCode());
        summary.put("planName", p.name());
        summary.put("planVersion", p.planVersion());
        summary.put("periodStart", p.periodStart().toString());
        summary.put("periodEnd", p.periodEnd().toString());
        summary.put("lineCount", lines.size());
        summary.put("totalPlannedHc", totalHc);
        if (p.changeReason() != null) {
            summary.put("changeReason", p.changeReason());
        }
        StartResult started = workflow.start(new StartRequest(PlanningCatalogues.PROCESS_PLAN,
                PlanningCatalogues.SUBJECT_PLAN, id, p.version() + 1, "rec.plan:" + id + ":" + (p.version() + 1),
                null, null, p.legalEntityId(), null, null, null, summary,
                Map.of("legalEntityId", p.legalEntityId().toString(), "totalPlannedHc", totalHc,
                        "lineCount", lines.size()), Map.of()));
        store.submitted(id, started.instanceId());
        if ("APPROVED".equals(started.status())) {
            applyOutcome(id, started.instanceId(), "APPROVED", null);
        }
        return get(id);
    }

    /** Applies a Core workflow outcome; ignored when it is about an older instance. */
    @RecTransactional
    public Map<String, Object> applyOutcome(UUID id, UUID instanceId, String outcome, UUID decider) {
        PlanRow p = store.planForUpdate(id).orElseThrow(() -> ApiException.notFound("Staffing plan", id));
        if (!Objects.equals(p.workflowInstanceId(), instanceId)
                || !Set.of("PENDING_APPROVAL", "RETURNED").contains(p.status())) {
            return Map.of("ignored", true, "status", p.status());
        }
        switch (outcome) {
            case "APPROVED" -> approve(p, decider);
            case "REJECTED" -> store.setStatus(id, "REJECTED");
            case "WITHDRAWN", "CANCELLED" -> store.setStatus(id, "DRAFT");
            default -> {
                return Map.of("ignored", true, "outcome", outcome);
            }
        }
        return Map.of("status", store.plan(id).orElseThrow().status());
    }

    /** A step was returned to the requester: the version becomes editable again (GAP-063). */
    @RecTransactional
    public void returned(UUID instanceId) {
        store.list(ScopePredicate.tenant(), null, "PENDING_APPROVAL").stream()
                .filter(p -> instanceId.equals(p.workflowInstanceId()))
                .forEach(p -> store.setStatus(p.id(), "RETURNED"));
    }

    private void approve(PlanRow p, UUID decider) {
        UUID superseded = null;
        for (PlanRow v : store.versions(p.legalEntityId(), p.planCode())) {
            if ("APPROVED".equals(v.status()) && !v.id().equals(p.id())) {
                store.superseded(v.id());
                superseded = v.id();
            }
        }
        store.approved(p.id(), decider);
        // P7: Core has no position-write API yet: lines wait as PENDING, the event is the hand-over.
        store.setCoreSync(p.id(), "PENDING");
        List<StaffingPlanApproved.Line> lines = store.lines(p.id()).stream()
                .map(l -> new StaffingPlanApproved.Line(l.id(), l.orgUnitId(), l.positionId(),
                        l.proposedPositionRef(), l.jobTitleId(), l.gradeId(), l.plannedHc(), l.plannedFte()))
                .toList();
        outbox.publish(StaffingPlanApproved.TYPE, "rec.staffing_plan", p.id(), p.legalEntityId(), p.periodStart(),
                new StaffingPlanApproved(TenantContext.current().tenantId(), p.id(),
                        p.legalEntityId(), p.planCode(), p.planVersion(), superseded, p.periodStart(), p.periodEnd(),
                        lines));
        audit.record(new BusinessAction("APPROVE", "rec", "staffing_plan", p.id(), p.legalEntityId(),
                Map.of("planCode", p.planCode(), "planVersion", String.valueOf(p.planVersion()))));
    }

    /**
     * BR-REC-006: Core retired (closed) or moved org units; flag the lines of open and approved plan versions. Lines
     * of an approved version keep the flag (only {@code remap_status} may change there) and pass it to the next
     * version.
     */
    @RecTransactional
    public int flagOrgUnits(Set<UUID> orgUnitIds, String remapStatus) {
        int n = 0;
        for (LineRow l : store.linesOfOrgUnits(orgUnitIds)) {
            if (!"ORG_UNIT_RETIRED".equals(l.remapStatus())) {
                store.setRemapStatus(l.id(), remapStatus);
                n++;
            }
        }
        return n;
    }

    // ============================================================================================ helpers

    private LineValues resolve(PlanRow p, LineInput in, LineRow current) {
        UUID orgUnit = in.orgUnitId() != null ? in.orgUnitId() : current == null ? null : current.orgUnitId();
        if (orgUnit == null) {
            throw ApiException.unprocessable("org-unit-required", "A plan line needs an org unit");
        }
        UUID position = current != null && in.positionId() == null ? current.positionId() : in.positionId();
        String ref = blank(in.proposedPositionRef())
                ? (current == null ? null : current.proposedPositionRef()) : in.proposedPositionRef().strip();
        if (position != null) {
            ref = null;
        }
        if (position == null && ref == null) {
            throw ApiException.unprocessable("position-required",
                    "Give the Core position or a proposed position reference");
        }
        int hc = pick(in.plannedHc(), current == null ? 0 : current.plannedHc());
        BigDecimal fte = in.plannedFte() != null ? in.plannedFte()
                : current != null && in.plannedHc() == null ? current.plannedFte() : BigDecimal.valueOf(hc);
        int hires = pick(in.plannedHires(), current == null ? 0 : current.plannedHires());
        int exits = pick(in.plannedExits(), current == null ? 0 : current.plannedExits());
        if (hc < 0 || fte.signum() < 0 || hires < 0 || exits < 0) {
            throw ApiException.unprocessable("negative-quantity", "Quantities cannot be negative");
        }
        UUID grade = in.gradeId() != null ? in.gradeId() : current == null ? null : current.gradeId();
        UUID jobTitle = in.jobTitleId() != null ? in.jobTitleId() : current == null ? null : current.jobTitleId();
        BigDecimal onCost = in.onCostRate() != null ? in.onCostRate()
                : current != null && current.onCostRate() != null ? current.onCostRate() : defaultOnCost(p);
        if (onCost.signum() < 0 || onCost.compareTo(BigDecimal.ONE) > 0) {
            throw ApiException.unprocessable("invalid-on-cost-rate", "The on-cost rate is a fraction between 0 and 1");
        }
        String basis = in.costBasis() == null ? null : in.costBasis().strip().toUpperCase(java.util.Locale.ROOT);
        if (basis != null && !COST_BASES.contains(basis)) {
            throw ApiException.unprocessable("invalid-cost-basis", "Cost basis is BAND_MIDPOINT, REFERENCE_POINT or MANUAL");
        }
        BigDecimal month;
        if (in.budgetCostMonth() != null) {
            if (in.budgetCostMonth().signum() < 0) {
                throw ApiException.unprocessable("negative-cost", "The budget cost cannot be negative");
            }
            month = in.budgetCostMonth();
            basis = "REFERENCE_POINT".equals(basis) ? basis : "MANUAL";
        } else if ("MANUAL".equals(basis) || (basis == null && current != null && "MANUAL".equals(current.costBasis())
                && in.gradeId() == null)) {
            month = current == null ? BigDecimal.ZERO : current.budgetCostMonth();
            basis = "MANUAL";
        } else {
            Optional<BigDecimal> mid = bands.ofGrade(grade, p.periodStart()).flatMap(SalaryBands.Band::midpoint);
            if (mid.isEmpty()) {
                throw ApiException.unprocessable("band-not-found",
                        "Payroll has no salary band for the grade: enter the budget cost manually",
                        grade == null ? Map.of() : Map.of("gradeId", grade));
            }
            month = PlanCost.monthly(mid.get(), fte, onCost);
            basis = "BAND_MIDPOINT";
        }
        return new LineValues(orgUnit, position, ref, jobTitle, grade,
                current == null ? null : current.actualHcAtStart(), current == null ? null : current.actualFteAtStart(),
                hc, fte, hires, exits, month, PlanCost.period(month, p.periodStart(), p.periodEnd()), onCost, basis);
    }

    private static LineValues values(LineRow l, BigDecimal month, BigDecimal period) {
        return new LineValues(l.orgUnitId(), l.positionId(), l.proposedPositionRef(), l.jobTitleId(), l.gradeId(),
                l.actualHcAtStart(), l.actualFteAtStart(), l.plannedHc(), l.plannedFte(), l.plannedHires(),
                l.plannedExits(), month, period, l.onCostRate(), l.costBasis());
    }

    private static boolean sameCell(LineRow a, LineRow b) {
        return a.orgUnitId().equals(b.orgUnitId()) && Objects.equals(a.positionId(), b.positionId())
                && Objects.equals(a.proposedPositionRef(), b.proposedPositionRef());
    }

    private BigDecimal defaultOnCost(PlanRow p) {
        try {
            Object v = settings.value(PlanningCatalogues.SETTING_ON_COST_RATE,
                    new Settings.Scope(p.legalEntityId(), null), p.periodStart());
            return v == null ? BigDecimal.ZERO : new BigDecimal(v.toString());
        } catch (RuntimeException e) {
            return BigDecimal.ZERO;
        }
    }

    private PlanRow visible(UUID id, String permission) {
        PlanRow p = store.plan(id).orElseThrow(() -> ApiException.notFound("Staffing plan", id));
        if (!authz.can(permission, new AuthorizationTarget.LegalEntity(p.legalEntityId()))) {
            throw ApiException.notFound("Staffing plan", id);
        }
        return p;
    }

    private PlanRow visibleForUpdate(UUID id) {
        PlanRow p = store.planForUpdate(id).orElseThrow(() -> ApiException.notFound("Staffing plan", id));
        if (!authz.can(RecruitmentPermissions.PLAN_UPDATE, new AuthorizationTarget.LegalEntity(p.legalEntityId()))) {
            throw ApiException.notFound("Staffing plan", id);
        }
        return p;
    }

    private PlanRow editable(UUID id) {
        PlanRow p = visibleForUpdate(id);
        if (!p.editable()) {
            throw ApiException.conflict("plan-read-only",
                    "Plan version " + p.planVersion() + " is " + p.status() + " and read-only; revise it instead");
        }
        return p;
    }

    private void requireOn(String permission, UUID legalEntityId) {
        if (!authz.can(permission, new AuthorizationTarget.LegalEntity(legalEntityId))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "out-of-scope",
                    "The legal entity is outside your data scope");
        }
    }

    private boolean costVisible(PlanRow p) {
        return authz.can(RecruitmentPermissions.PLAN_COST_VIEW, new AuthorizationTarget.LegalEntity(p.legalEntityId()));
    }

    private PlanView view(PlanRow p, List<LineRow> lines, boolean cost, BigDecimal settingOnCost) {
        List<LineView> lv = new ArrayList<>();
        int hc = 0;
        BigDecimal fte = BigDecimal.ZERO;
        BigDecimal total = BigDecimal.ZERO;
        for (LineRow l : lines) {
            lv.add(lineView(l, cost));
            hc += l.plannedHc();
            fte = fte.add(l.plannedFte());
            total = total.add(l.budgetCostPeriod());
        }
        return new PlanView(p.id(), p.legalEntityId(), p.planCode(), p.name(), p.periodStart(), p.periodEnd(),
                p.planVersion(), p.previousVersionId(), p.changeReason(), p.currencyCode(), p.status(),
                p.workflowInstanceId(), p.submittedAt(), p.approvedAt(), p.supersededAt(), cost, hc, fte,
                cost && !lines.isEmpty() ? total : null, p.version(), lv, warnings(lines, settingOnCost));
    }

    /** D-rec-dev1-04: warn while the employer on-cost is not configured; only editable versions can still fix it. */
    private static List<PlanWarning> warnings(List<LineRow> lines, BigDecimal settingOnCost) {
        boolean settingZero = settingOnCost == null || settingOnCost.signum() == 0;
        List<UUID> zeroLines = lines.stream().filter(l -> l.onCostRate() == null || l.onCostRate().signum() == 0)
                .map(LineRow::id).toList();
        if (!settingZero && zeroLines.isEmpty()) {
            return List.of();
        }
        String msg = settingZero
                ? "Chưa cấu hình chi phí NSDLĐ: tỷ lệ " + PlanningCatalogues.SETTING_ON_COST_RATE + " của pháp nhân"
                        + " đang là 0, ngân sách chưa gồm BHXH/BHYT/BHTN phần người sử dụng lao động"
                : "Chưa cấu hình chi phí NSDLĐ: " + zeroLines.size() + " dòng kế hoạch có tỷ lệ chi phí NSDLĐ bằng 0";
        return List.of(new PlanWarning(WARNING_ON_COST_ZERO, msg, settingZero, zeroLines));
    }

    private static LineView lineView(LineRow l, boolean cost) {
        return new LineView(l.id(), l.orgUnitId(), l.positionId(), l.proposedPositionRef(), l.jobTitleId(),
                l.gradeId(), l.actualHcAtStart(), l.actualFteAtStart(), l.plannedHc(), l.plannedFte(),
                l.plannedHires(), l.plannedExits(), cost ? l.budgetCostMonth() : null,
                cost ? l.budgetCostPeriod() : null, l.onCostRate(), l.costBasis(), l.coreSyncStatus(),
                l.remapStatus(), l.version());
    }

    private static void checkPeriod(LocalDate s, LocalDate e) {
        if (e.isBefore(s)) {
            throw ApiException.unprocessable("invalid-period", "The plan period ends before it starts");
        }
    }

    private static int pick(Integer v, int fallback) {
        return v == null ? fallback : v;
    }

    static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
