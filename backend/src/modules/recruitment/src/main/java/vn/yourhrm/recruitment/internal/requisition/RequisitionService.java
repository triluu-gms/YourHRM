package vn.yourhrm.recruitment.internal.requisition;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;
import vn.yourhrm.core.api.JobCatalogue;
import vn.yourhrm.core.api.Numbering;
import vn.yourhrm.core.api.OrgStructureLabels;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.recruitment.api.RequisitionStatusChanged;
import vn.yourhrm.recruitment.internal.infra.RecTransactional;
import vn.yourhrm.recruitment.internal.plan.PlanningCatalogues;
import vn.yourhrm.recruitment.internal.plan.PlanningOutbox;
import vn.yourhrm.recruitment.internal.plan.SalaryBands;
import vn.yourhrm.recruitment.internal.requisition.PlanCoverage.Check;
import vn.yourhrm.recruitment.internal.requisition.RequisitionStore.RequisitionRow;
import vn.yourhrm.recruitment.internal.requisition.RequisitionStore.Values;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.auth.api.ScopePredicate;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.workflow.api.WorkflowService;
import vn.yourhrm.shared.workflow.api.WorkflowService.StartRequest;
import vn.yourhrm.shared.workflow.api.WorkflowService.StartResult;

/**
 * Job requisitions (P-REC-02, BR-REC-007..011, 019; P8, P11 {@code rec.REQUISITION}).
 *
 * <p>A requisition is raised only for org units in the requester's data scope of {@code rec.requisition.create} (HR
 * with a TENANT scope may raise anywhere, BR-REC-011). The plan check (BR-REC-008) classifies it WITHIN_PLAN /
 * OVER_PLAN / UNPLANNED, again at submit. The proposed range is checked against Payroll's band of the grade
 * (BR-REC-010): outside it needs a justification, and {@code outOfBand} is a condition field so the tenant's definition
 * can add the extra step. Approval runs in Core; approved, on hold, resumed, closed, cancelled and filled are published
 * as {@code rec.RequisitionStatusChanged}, and the opening slice reacts to them (BR-REC-019: postings come down).
 */
@Service
public class RequisitionService {

    static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");
    static final Set<String> REASONS = Set.of("NEW", "REPLACEMENT", "TEMPORARY");
    static final Set<String> EMPLOYMENT_TYPES = Set.of("FULL_TIME", "PART_TIME");
    static final Set<String> BASES = Set.of("GROSS", "NET");
    public static final String SEQUENCE = "REC_REQUISITION";

    public record TeamMember(UUID userAccountId, String role) {
    }

    public record RequisitionInput(UUID legalEntityId, UUID orgUnitId, UUID positionId, UUID jobTitleId,
            UUID gradeId, Integer vacancies, String reason, UUID replacedEmploymentId, String employmentType,
            String contractTypeCode, UUID workLocationId, LocalDate targetStartDate, String salaryBasis,
            BigDecimal salaryMin, BigDecimal salaryMax, String currencyCode, String outOfBandJustification,
            String jdText, List<TeamMember> hiringTeam) {
    }

    /** Plan check details (BR-REC-008), shown to the requester and approvers. */
    public record PlanCheckView(String classification, UUID staffingPlanId, UUID staffingPlanLineId,
            Integer plannedHc, Integer actualHc, Integer openOnLine, Integer acceptedOnLine, Integer available) {
    }

    /** A requisition; salary amounts are null unless the caller holds the compensation permission. */
    public record RequisitionView(UUID id, String code, UUID legalEntityId, UUID orgUnitId, String orgUnitName,
            UUID positionId, UUID jobTitleId, String jobTitleName, UUID gradeId, UUID staffingPlanLineId,
            String classification, int vacancies, int filledCount, int reservedCount, int openVacancies,
            String reason, UUID replacedEmploymentId, String employmentType, String contractTypeCode,
            UUID workLocationId, LocalDate targetStartDate, String salaryBasis, boolean compensationVisible,
            BigDecimal salaryMin, BigDecimal salaryMax, String currencyCode, boolean outOfBand,
            String outOfBandJustification, BigDecimal bandMin, BigDecimal bandMax, String jdText,
            List<TeamMember> hiringTeam, UUID requestedBy, UUID workflowInstanceId, String status,
            Instant submittedAt, Instant approvedAt, Instant closedAt, String closeReasonCode, Instant createdAt,
            int version) {
    }

    private final RequisitionStore store;
    private final PlanCoverage coverage;
    private final SalaryBands bands;
    private final AuthorizationService authz;
    private final WorkflowService workflow;
    private final PlanningOutbox outbox;
    private final AuditLog audit;
    private final Numbering numbering;
    private final JobCatalogue jobs;
    private final OrgStructureLabels labels;
    private final JsonMapper json;

    public RequisitionService(RequisitionStore store, PlanCoverage coverage, SalaryBands bands,
            AuthorizationService authz, WorkflowService workflow, PlanningOutbox outbox, AuditLog audit,
            Numbering numbering, JobCatalogue jobs, OrgStructureLabels labels, JsonMapper json) {
        this.store = store;
        this.coverage = coverage;
        this.bands = bands;
        this.authz = authz;
        this.workflow = workflow;
        this.outbox = outbox;
        this.audit = audit;
        this.numbering = numbering;
        this.jobs = jobs;
        this.labels = labels;
        this.json = json;
    }

    static LocalDate today() {
        return LocalDate.now(VN);
    }

    // ============================================================================================ queries

    @RecTransactional(readOnly = true)
    public List<RequisitionView> list(String status, UUID orgUnitId, UUID legalEntityId, int limit, int offset) {
        ScopePredicate scope = authz.scopeFor(RecruitmentPermissions.REQUISITION_VIEW, today());
        ScopePredicate comp = authz.scopeFor(RecruitmentPermissions.REQUISITION_COMPENSATION_VIEW, today());
        List<RequisitionRow> rows = store.list(scope, status, orgUnitId, legalEntityId, Math.min(Math.max(limit, 1),
                500), Math.max(offset, 0));
        Map<UUID, OrgStructureLabels.Label> units = labels.orgUnits(
                rows.stream().map(RequisitionRow::orgUnitId).distinct().toList(), today());
        Map<UUID, JobCatalogue.JobTitle> titles = jobs.jobTitles(
                rows.stream().map(RequisitionRow::jobTitleId).filter(Objects::nonNull).distinct().toList());
        return rows.stream().map(r -> view(r, comp.covers(r.legalEntityId(), r.orgUnitId(), r.workLocationId(), null),
                units, titles, false)).toList();
    }

    @RecTransactional(readOnly = true)
    public RequisitionView get(UUID id) {
        RequisitionRow r = visible(id);
        boolean comp = canSeeCompensation(r);
        if (comp && (r.salaryMin() != null || r.salaryMax() != null)) {
            audit.record(new BusinessAction("VIEW_COMPENSATION", "rec", "requisition", r.id(), r.legalEntityId(),
                    Map.of("code", r.code())));
        }
        return view(r, comp, null, null, true);
    }

    /** BR-REC-008 dry run: what the plan check says for these values (no write). */
    @RecTransactional(readOnly = true)
    public PlanCheckView planCheck(UUID legalEntityId, UUID orgUnitId, UUID positionId, int vacancies,
            LocalDate targetStart) {
        requireScope(RecruitmentPermissions.REQUISITION_CREATE, orgUnitId);
        return checkView(coverage.check(legalEntityId, orgUnitId, positionId, vacancies, targetStart, null, today()));
    }

    @RecTransactional(readOnly = true)
    public PlanCheckView planCheck(UUID id) {
        RequisitionRow r = visible(id);
        return checkView(coverage.check(r.legalEntityId(), r.orgUnitId(), r.positionId(), r.vacancies(),
                r.targetStartDate(), r.id(), today()));
    }

    // ============================================================================================ commands

    @RecTransactional
    public RequisitionView create(RequisitionInput in) {
        Values v = resolve(in, null);
        requireScope(RecruitmentPermissions.REQUISITION_CREATE, v.orgUnitId());
        UUID id = store.insert(nextCode(v.legalEntityId()), v);
        return get(id);
    }

    @RecTransactional
    public RequisitionView update(UUID id, RequisitionInput in) {
        RequisitionRow r = forUpdate(id, RecruitmentPermissions.REQUISITION_CREATE);
        if (!r.editable()) {
            throw ApiException.conflict("requisition-not-editable",
                    "Requisition " + r.code() + " is " + r.status() + " and cannot be changed");
        }
        Values v = resolve(in, r);
        requireScope(RecruitmentPermissions.REQUISITION_CREATE, v.orgUnitId());
        store.update(id, v);
        return get(id);
    }

    /** BR-REC-009: re-runs the plan and band checks and starts {@code rec.REQUISITION} in Core. */
    @RecTransactional
    public RequisitionView submit(UUID id) {
        RequisitionRow r = forUpdate(id, RecruitmentPermissions.REQUISITION_CREATE);
        if (!r.editable()) {
            throw ApiException.conflict("requisition-not-editable",
                    "Requisition " + r.code() + " is " + r.status() + " and cannot be submitted");
        }
        Values v = resolve(input(r), r);   // fresh plan check and band check
        store.update(id, v);
        if (r.workflowInstanceId() != null && "RETURNED".equals(r.status())) {
            workflow.cancelByOwner(r.workflowInstanceId(), "Resubmitted after changes");
        }
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("code", r.code());
        title(v.jobTitleId()).ifPresent(t -> summary.put("jobTitle", t));
        Optional.ofNullable(labels.orgUnits(List.of(v.orgUnitId()), today()).get(v.orgUnitId()))
                .ifPresent(l -> summary.put("orgUnit", l.name()));
        summary.put("vacancies", v.vacancies());
        summary.put("reason", v.reason());
        summary.put("classification", v.classification());
        summary.put("outOfBand", v.outOfBand());
        if (v.outOfBandJustification() != null) {
            summary.put("outOfBandJustification", v.outOfBandJustification());
        }
        if (v.targetStartDate() != null) {
            summary.put("targetStartDate", v.targetStartDate().toString());
        }
        Map<String, Object> conditions = new LinkedHashMap<>();
        conditions.put("classification", v.classification());
        conditions.put("outOfBand", v.outOfBand());
        conditions.put("orgUnitId", v.orgUnitId().toString());
        conditions.put("legalEntityId", v.legalEntityId().toString());
        conditions.put("vacancies", v.vacancies());
        conditions.put("reason", v.reason());
        if (v.gradeId() != null) {
            conditions.put("gradeId", v.gradeId().toString());
        }
        if (v.salaryMax() != null) {
            conditions.put("salaryMax", v.salaryMax());
        }
        int subjectVersion = r.version() + 2;
        StartResult started = workflow.start(new StartRequest(PlanningCatalogues.PROCESS_REQUISITION,
                PlanningCatalogues.SUBJECT_REQUISITION, id, subjectVersion,
                "rec.requisition:" + id + ":" + subjectVersion, null, null, v.legalEntityId(), v.orgUnitId(),
                v.workLocationId(), null, summary, conditions, Map.of()));
        store.submitted(id, started.instanceId());
        if ("APPROVED".equals(started.status())) {
            applyOutcome(id, started.instanceId(), "APPROVED");
        }
        return get(id);
    }

    @RecTransactional
    public Map<String, Object> applyOutcome(UUID id, UUID instanceId, String outcome) {
        RequisitionRow r = store.findForUpdate(id).orElseThrow(() -> ApiException.notFound("Requisition", id));
        if (!Objects.equals(r.workflowInstanceId(), instanceId)
                || !Set.of("PENDING_APPROVAL", "RETURNED").contains(r.status())) {
            return Map.of("ignored", true, "status", r.status());
        }
        switch (outcome) {
            case "APPROVED" -> {
                store.setStatus(id, "APPROVED");
                publish(store.find(id).orElseThrow(), "APPROVED");
            }
            case "REJECTED" -> store.setStatus(id, "REJECTED");
            case "WITHDRAWN", "CANCELLED" -> store.setStatus(id, "DRAFT");
            default -> {
                return Map.of("ignored", true, "outcome", outcome);
            }
        }
        return Map.of("status", store.find(id).orElseThrow().status());
    }

    @RecTransactional
    public void returned(UUID instanceId) {
        store.byWorkflowInstance(instanceId).filter(r -> "PENDING_APPROVAL".equals(r.status()))
                .ifPresent(r -> store.setStatus(r.id(), "RETURNED"));
    }

    /** BR-REC-019: put on hold; openings go on hold and their postings come down. */
    @RecTransactional
    public RequisitionView hold(UUID id, String reason) {
        RequisitionRow r = forUpdate(id, RecruitmentPermissions.REQUISITION_UPDATE);
        if (!"APPROVED".equals(r.status())) {
            throw ApiException.conflict("requisition-not-approved", "Only an approved requisition can be put on hold");
        }
        store.setStatus(id, "ON_HOLD");
        publish(store.find(id).orElseThrow(), "ON_HOLD");
        audit(r, "HOLD", reason);
        return get(id);
    }

    @RecTransactional
    public RequisitionView resume(UUID id) {
        RequisitionRow r = forUpdate(id, RecruitmentPermissions.REQUISITION_UPDATE);
        if (!"ON_HOLD".equals(r.status())) {
            throw ApiException.conflict("requisition-not-on-hold", "The requisition is not on hold");
        }
        store.setStatus(id, "APPROVED");
        publish(store.find(id).orElseThrow(), "RESUMED");
        return get(id);
    }

    /**
     * Close (CLOSED, e.g. filled outside the system or no longer needed) or cancel (CANCELLED) with a reason code;
     * a draft or returned requisition can only be cancelled. BR-REC-019: openings close and postings come down.
     */
    @RecTransactional
    public RequisitionView close(UUID id, boolean cancel, String reasonCode) {
        RequisitionRow r = forUpdate(id, RecruitmentPermissions.REQUISITION_UPDATE);
        if (reasonCode == null || reasonCode.isBlank()) {
            throw ApiException.unprocessable("reason-required", "Give the reason for closing the requisition");
        }
        Set<String> from = cancel ? Set.of("DRAFT", "RETURNED", "APPROVED", "ON_HOLD", "REJECTED")
                : Set.of("APPROVED", "ON_HOLD");
        if (!from.contains(r.status())) {
            throw ApiException.conflict("requisition-final",
                    "Requisition " + r.code() + " is " + r.status() + " and cannot be " + (cancel ? "cancelled"
                            : "closed"));
        }
        if (r.reservedCount() > 0) {
            throw ApiException.conflict("requisition-has-accepted-offers",
                    "Accepted offers still hold vacancies of this requisition");
        }
        String status = cancel ? "CANCELLED" : "CLOSED";
        store.close(id, status, reasonCode.strip());
        if (Set.of("APPROVED", "ON_HOLD").contains(r.status())) {
            publish(store.find(id).orElseThrow(), status);
        }
        audit(r, cancel ? "CANCEL" : "CLOSE", reasonCode);
        return get(id);
    }

    // ============================================================================================ helpers

    void publish(RequisitionRow r, String change) {
        boolean last = Set.of("CANCELLED", "CLOSED", "FILLED").contains(r.status());
        outbox.publish(RequisitionStatusChanged.TYPE, "rec.requisition", r.id(), r.legalEntityId(), today(),
                new RequisitionStatusChanged(TenantContext.current().tenantId(), r.id(), r.code(), r.legalEntityId(),
                        r.orgUnitId(), r.positionId(), change, r.status(), r.vacancies(), r.filledCount(),
                        r.reservedCount(), last ? 0 : r.openVacancies(), today()));
    }

    private void audit(RequisitionRow r, String action, String reason) {
        audit.record(new BusinessAction(action, "rec", "requisition", r.id(), r.legalEntityId(),
                reason == null ? Map.of("code", r.code()) : Map.of("code", r.code(), "reason", reason)));
    }

    private Values resolve(RequisitionInput in, RequisitionRow current) {
        UUID le = pick(in.legalEntityId(), current == null ? null : current.legalEntityId());
        UUID ou = pick(in.orgUnitId(), current == null ? null : current.orgUnitId());
        if (le == null || ou == null) {
            throw ApiException.unprocessable("requisition-incomplete", "Legal entity and org unit are required");
        }
        UUID position = pick(in.positionId(), current == null ? null : current.positionId());
        UUID jobTitle = pick(in.jobTitleId(), current == null ? null : current.jobTitleId());
        UUID grade = pick(in.gradeId(), current == null ? null : current.gradeId());
        int vacancies = in.vacancies() != null ? in.vacancies() : current == null ? 1 : current.vacancies();
        if (vacancies < 1) {
            throw ApiException.unprocessable("invalid-vacancies", "A requisition has at least one vacancy");
        }
        String reason = upper(pick(in.reason(), current == null ? null : current.reason()));
        if (reason == null || !REASONS.contains(reason)) {
            throw ApiException.unprocessable("invalid-reason", "Reason is NEW, REPLACEMENT or TEMPORARY");
        }
        UUID replaced = pick(in.replacedEmploymentId(), current == null ? null : current.replacedEmploymentId());
        if ("REPLACEMENT".equals(reason) && replaced == null) {
            throw ApiException.unprocessable("replaced-employee-required",
                    "A replacement requisition names the employee who is replaced");
        }
        if (!"REPLACEMENT".equals(reason)) {
            replaced = null;
        }
        String empType = upper(pick(in.employmentType(), current == null ? "FULL_TIME" : current.employmentType()));
        if (!EMPLOYMENT_TYPES.contains(empType)) {
            throw ApiException.unprocessable("invalid-employment-type", "Employment type is FULL_TIME or PART_TIME");
        }
        String basis = upper(pick(in.salaryBasis(), current == null ? "GROSS" : current.salaryBasis()));
        if (!BASES.contains(basis)) {
            throw ApiException.unprocessable("invalid-salary-basis", "Salary basis is GROSS or NET");
        }
        BigDecimal min = in.salaryMin() != null ? in.salaryMin() : current == null ? null : current.salaryMin();
        BigDecimal max = in.salaryMax() != null ? in.salaryMax() : current == null ? null : current.salaryMax();
        if ((min != null && min.signum() < 0) || (max != null && max.signum() < 0)
                || (min != null && max != null && min.compareTo(max) > 0)) {
            throw ApiException.unprocessable("invalid-salary-range", "The salary range is invalid");
        }
        LocalDate start = pick(in.targetStartDate(), current == null ? null : current.targetStartDate());
        String justification = blankToNull(pick(in.outOfBandJustification(),
                current == null ? null : current.outOfBandJustification()));
        // BR-REC-010: the range must lie inside the grade's band, else a justification (and an extra step)
        boolean outOfBand = false;
        Optional<SalaryBands.Band> band = bands.ofGrade(grade, start == null ? today() : start);
        if (band.isPresent() && (min != null || max != null) && !band.get().contains(min, max)) {
            outOfBand = true;
            if (justification == null) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "out-of-band-justification-required",
                        "The proposed salary range is outside the grade's band: give a justification",
                        bandProps(band.get()));
            }
        }
        if (!outOfBand) {
            justification = null;
        }
        Check check = coverage.check(le, ou, position, vacancies, start, current == null ? null : current.id(),
                today());
        String team = json.writeValueAsString(in.hiringTeam() != null ? in.hiringTeam()
                : current == null ? List.of() : team(current.hiringTeamJson()));
        return new Values(le, ou, position, jobTitle, grade, check.lineId(), check.classification(), vacancies, reason,
                replaced, empType, pick(in.contractTypeCode(), current == null ? null : current.contractTypeCode()),
                pick(in.workLocationId(), current == null ? null : current.workLocationId()), start, basis, min, max,
                pick(in.currencyCode(), current == null ? "VND" : current.currencyCode()), outOfBand, justification,
                pick(in.jdText(), current == null ? null : current.jdText()), team);
    }

    private static Map<String, Object> bandProps(SalaryBands.Band b) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (b.min() != null) {
            m.put("bandMin", b.min());
        }
        if (b.max() != null) {
            m.put("bandMax", b.max());
        }
        return m;
    }

    private static RequisitionInput input(RequisitionRow r) {
        return new RequisitionInput(null, null, null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null);
    }

    private String nextCode(UUID le) {
        try {
            return numbering.next(SEQUENCE, le, today());
        } catch (RuntimeException e) {
            // no number series configured: a readable fallback, unique by the id suffix
            return "REQ-" + today().getYear() + "-" + Ids.newId().toString().substring(24).toUpperCase(Locale.ROOT);
        }
    }

    private Optional<String> title(UUID jobTitleId) {
        if (jobTitleId == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(jobs.jobTitles(List.of(jobTitleId)).get(jobTitleId)).map(JobCatalogue.JobTitle::nameVi);
    }

    private RequisitionRow visible(UUID id) {
        RequisitionRow r = store.find(id).orElseThrow(() -> ApiException.notFound("Requisition", id));
        if (!covers(RecruitmentPermissions.REQUISITION_VIEW, r)) {
            throw ApiException.notFound("Requisition", id);
        }
        return r;
    }

    private RequisitionRow forUpdate(UUID id, String permission) {
        RequisitionRow r = store.findForUpdate(id).orElseThrow(() -> ApiException.notFound("Requisition", id));
        if (!covers(permission, r)) {
            throw ApiException.notFound("Requisition", id);
        }
        return r;
    }

    private boolean covers(String permission, RequisitionRow r) {
        return authz.scopeFor(permission, today()).covers(r.legalEntityId(), r.orgUnitId(), r.workLocationId(), null);
    }

    private boolean canSeeCompensation(RequisitionRow r) {
        return covers(RecruitmentPermissions.REQUISITION_COMPENSATION_VIEW, r);
    }

    /** BR-REC-011: the org unit must be in the caller's scope (HR with TENANT scope: any). */
    private void requireScope(String permission, UUID orgUnitId) {
        if (!authz.can(permission, new AuthorizationTarget.OrgUnit(orgUnitId))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "out-of-scope", "The org unit is outside your data scope");
        }
    }

    private RequisitionView view(RequisitionRow r, boolean comp, Map<UUID, OrgStructureLabels.Label> units,
            Map<UUID, JobCatalogue.JobTitle> titles, boolean withBand) {
        OrgStructureLabels.Label unit = units != null ? units.get(r.orgUnitId())
                : labels.orgUnits(List.of(r.orgUnitId()), today()).get(r.orgUnitId());
        String title = r.jobTitleId() == null ? null : titles != null
                ? Optional.ofNullable(titles.get(r.jobTitleId())).map(JobCatalogue.JobTitle::nameVi).orElse(null)
                : title(r.jobTitleId()).orElse(null);
        Optional<SalaryBands.Band> band = withBand && comp
                ? bands.ofGrade(r.gradeId(), r.targetStartDate() == null ? today() : r.targetStartDate())
                : Optional.empty();
        return new RequisitionView(r.id(), r.code(), r.legalEntityId(), r.orgUnitId(),
                unit == null ? null : unit.name(), r.positionId(), r.jobTitleId(), title, r.gradeId(),
                r.staffingPlanLineId(), r.classification(), r.vacancies(), r.filledCount(), r.reservedCount(),
                r.openVacancies(), r.reason(), r.replacedEmploymentId(), r.employmentType(), r.contractTypeCode(),
                r.workLocationId(), r.targetStartDate(), r.salaryBasis(), comp, comp ? r.salaryMin() : null,
                comp ? r.salaryMax() : null, r.currencyCode(), r.outOfBand(), r.outOfBandJustification(),
                band.map(SalaryBands.Band::min).orElse(null), band.map(SalaryBands.Band::max).orElse(null),
                r.jdText(), team(r.hiringTeamJson()), r.requestedBy(), r.workflowInstanceId(), r.status(),
                r.submittedAt(), r.approvedAt(), r.closedAt(), r.closeReasonCode(), r.createdAt(), r.version());
    }

    List<TeamMember> team(String jsonText) {
        if (jsonText == null || jsonText.isBlank()) {
            return List.of();
        }
        return json.readValue(jsonText, new TypeReference<List<TeamMember>>() { });
    }

    private static PlanCheckView checkView(Check c) {
        return new PlanCheckView(c.classification(), c.planId(), c.lineId(), c.plannedHc(), c.actualHc(),
                c.openOnLine(), c.acceptedOnLine(), c.available());
    }

    private static <T> T pick(T value, T fallback) {
        return value != null ? value : fallback;
    }

    private static String upper(String s) {
        return s == null ? null : s.strip().toUpperCase(Locale.ROOT);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
