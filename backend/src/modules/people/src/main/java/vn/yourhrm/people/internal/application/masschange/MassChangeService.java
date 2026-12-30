package vn.yourhrm.people.internal.application.masschange;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.EmployeeAccess;
import vn.yourhrm.people.internal.application.assignment.ChangeReasonCatalogue;
import vn.yourhrm.people.internal.domain.assignment.ChangeReason;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.people.internal.infra.masschange.MassChangeStore;
import vn.yourhrm.people.internal.infra.masschange.MassChangeStore.Batch;
import vn.yourhrm.people.internal.infra.masschange.MassChangeStore.Item;
import vn.yourhrm.people.internal.infra.masschange.MassChangeStore.NewItem;
import vn.yourhrm.people.internal.infra.masschange.MassChangeStore.Progress;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;
import vn.yourhrm.shared.workflow.api.WorkflowService;
import vn.yourhrm.shared.workflow.api.WorkflowService.StartRequest;
import vn.yourhrm.shared.workflow.api.WorkflowService.StartResult;

/**
 * Dev1 ppl-p2, BR-PPL-036 / NFR-PPL-004: mass change. HR selects employees of one legal entity (by id and / or by org
 * unit), sets the same change (reason, effective date, the attributes that change) and submits it once for approval
 * (Core process {@code hr.MASS_CHANGE}); on approval {@link MassChangeRunner} applies it asynchronously, one
 * transaction and one individual decision per employee, with progress and a per-row error list. Failed rows can be
 * fixed (per-row overrides) or skipped and the batch re-run. The same engine runs the reorg mapping (BR-PPL-039).
 */
@Service
public class MassChangeService {

    public static final String PROCESS_TYPE = "hr.MASS_CHANGE";
    public static final String SUBJECT_TYPE = "hr.mass_change";
    /** Attributes a mass change may set; the others carry over from each employee's primary version. */
    public static final Set<String> TEMPLATE_KEYS = Set.of("orgUnitId", "positionId", "jobTitleId", "gradeId",
            "managerEmploymentId", "locationId", "costCentreId");
    public static final int MAX_ITEMS = 10_000;

    /** {@code template}: attribute name ({@link #TEMPLATE_KEYS}) to the new id. */
    public record Create(String title, String reasonCode, LocalDate effectiveDate, Map<String, UUID> template,
            List<UUID> employmentIds, List<UUID> orgUnitIds, String signatoryName, String signatoryTitle,
            String comment) {
    }

    public record BatchView(UUID id, String kind, String title, UUID legalEntityId, String reasonCode,
            LocalDate effectiveDate, Map<String, Object> template, String signatoryName, String signatoryTitle,
            String comment, String status, UUID workflowInstanceId, UUID reorgPackageId, String reorgPackageCode,
            int total, int pending, int applied, int failed, int skipped, int runCount, Instant startedAt,
            Instant finishedAt, Instant createdAt) {
    }

    public record ItemView(UUID id, UUID employmentId, String employeeNo, String fullName,
            Map<String, Object> target, String status, String errorCode, String errorMessage, UUID assignmentId,
            UUID decisionId, String decisionNo, int attempts, Instant processedAt) {
    }

    private final HrDb db;
    private final MassChangeStore store;
    private final ChangeReasonCatalogue reasons;
    private final EmployeeAccess access;
    private final WorkflowService workflow;
    private final MassChangeRunner runner;
    private final AuditLog audit;
    private final BusinessClock clock;
    private final AuthorizationService authz;

    public MassChangeService(HrDb db, MassChangeStore store, ChangeReasonCatalogue reasons, EmployeeAccess access,
            WorkflowService workflow, MassChangeRunner runner, AuditLog audit, BusinessClock clock,
            AuthorizationService authz) {
        this.authz = authz;
        this.db = db;
        this.store = store;
        this.reasons = reasons;
        this.access = access;
        this.workflow = workflow;
        this.runner = runner;
        this.audit = audit;
        this.clock = clock;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    // ------------------------------------------------------------------------------------------------ commands

    @HrTransactional
    public BatchView create(Create c) {
        if (c.effectiveDate() == null || c.title() == null || c.title().isBlank()) {
            throw ApiException.unprocessable("invalid-mass-change", "title and effectiveDate are required");
        }
        ChangeReason reason = reasons.require(c.reasonCode(), clock.today());
        if (!"PRIMARY".equals(reason.assignmentType())) {
            throw ApiException.unprocessable("mass-change-reason",
                    "A mass change uses a reason that changes the primary assignment (not " + reason.assignmentType()
                            + ")");
        }
        Map<String, Object> template = template(c.template());
        Set<UUID> ids = new LinkedHashSet<>(c.employmentIds() == null ? List.of() : c.employmentIds());
        if (c.orgUnitIds() != null && !c.orgUnitIds().isEmpty()) {
            ids.addAll(db.jdbc().sql("""
                            select distinct a.employment_id from hr.assignment a
                              join hr.employment e on e.tenant_id = a.tenant_id and e.id = a.employment_id
                             where a.tenant_id = :t and a.assignment_type = 'PRIMARY' and a.superseded_at is null
                               and a.org_unit_id in (:ous) and a.valid_during @> cast(:d as date)
                               and e.status in ('ACTIVE', 'SUSPENDED')""")
                    .param("t", tenant()).param("ous", Set.copyOf(c.orgUnitIds())).param("d", c.effectiveDate())
                    .query(UUID.class).list());
        }
        if (ids.isEmpty()) {
            throw ApiException.unprocessable("no-employees", "Select at least one employee or org unit");
        }
        if (ids.size() > MAX_ITEMS) {
            throw ApiException.unprocessable("too-many-employees", "At most " + MAX_ITEMS + " employees per batch");
        }
        Map<UUID, Map<String, Object>> targets = new LinkedHashMap<>();
        ids.forEach(e -> targets.put(e, Map.of()));
        return insert(c.title(), reason, c.effectiveDate(), template, targets, c.signatoryName(), c.signatoryTitle(),
                c.comment());
    }

    /**
     * A DRAFT batch with a change of its own per employee ({@link #TEMPLATE_KEYS} plus {@code effectiveDate}), e.g. the
     * grade-step proposal (BR-PPL-042). Same checks as {@link #create}.
     */
    @HrTransactional
    public BatchView createWithTargets(String title, String reasonCode, LocalDate effectiveDate,
            Map<UUID, Map<String, Object>> targets, String comment) {
        ChangeReason reason = reasons.require(reasonCode, clock.today());
        if (targets.isEmpty() || targets.size() > MAX_ITEMS) {
            throw ApiException.unprocessable("no-employees", "Between 1 and " + MAX_ITEMS + " employees");
        }
        return insert(title, reason, effectiveDate, Map.of(), targets, null, null, comment);
    }

    private BatchView insert(String title, ChangeReason reason, LocalDate effectiveDate, Map<String, Object> template,
            Map<UUID, Map<String, Object>> targets, String signatoryName, String signatoryTitle, String comment) {
        UUID le = legalEntityOf(targets.keySet(), effectiveDate);
        UUID id = Ids.newId();
        store.insertBatch(new Batch(id, "MASS_CHANGE", title.strip(), le, reason.code(), effectiveDate, template,
                signatoryName, signatoryTitle, comment, "DRAFT", null, null, null, targets.size(), 0, 0, 0, 0, null,
                null, null, null, 0));
        store.insertItems(id, targets.entrySet().stream()
                .map(e -> new NewItem(e.getKey(), e.getValue(), null, null, null, null)).toList());
        audit.record(new BusinessAction("CREATE_MASS_CHANGE", "hr", "mass_change_batch", id, le,
                Map.of("reasonCode", reason.code(), "effectiveDate", effectiveDate.toString(),
                        "employees", String.valueOf(targets.size()))));
        return get(id);
    }

    /** Sends a DRAFT batch for approval (one workflow for the whole batch). */
    @HrTransactional
    public BatchView submit(UUID batchId) {
        Batch b = requireMassChange(batchId);
        if (!"DRAFT".equals(b.status())) {
            throw ApiException.conflict("mass-change-not-draft", "The batch is " + b.status());
        }
        Progress p = store.progress(batchId);
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("title", b.title());
        summary.put("reasonCode", b.reasonCode());
        summary.put("effectiveDate", b.effectiveDate().toString());
        summary.put("employees", p.total());
        StartResult started = workflow.start(new StartRequest(PROCESS_TYPE, SUBJECT_TYPE, batchId, b.version(),
                SUBJECT_TYPE + ":" + batchId, null, null, b.legalEntityId(), null, null, null, summary,
                Map.of("reasonCode", b.reasonCode()), Map.of()));
        store.submitted(batchId, started.instanceId());
        if ("APPROVED".equals(started.status())) {
            approved(batchId, started.instanceId());
        }
        return get(batchId);
    }

    /**
     * Outcome of the batch's workflow (listener): APPROVED starts the run after commit, REJECTED / CANCELLED closes
     * the batch. Idempotent (only a PENDING_APPROVAL batch moves).
     *
     * @return true when this call started the run
     */
    @HrTransactional
    public boolean onWorkflowCompleted(UUID batchId, UUID instanceId, String outcome) {
        Batch b = store.lock(batchId).orElse(null);
        if (b == null || !"PENDING_APPROVAL".equals(b.status())) {
            return false;
        }
        if ("APPROVED".equals(outcome)) {
            approved(batchId, instanceId);
            return true;
        }
        store.setStatus(batchId, "CANCELLED".equals(outcome) ? "CANCELLED" : "REJECTED");
        return false;
    }

    private void approved(UUID batchId, UUID instanceId) {
        store.setStatus(batchId, "APPROVED");
        runner.startAfterCommit(batchId);
    }

    @HrTransactional
    public BatchView cancel(UUID batchId) {
        Batch b = requireMassChange(batchId);
        if (!"DRAFT".equals(b.status()) && !"PENDING_APPROVAL".equals(b.status())) {
            throw ApiException.conflict("mass-change-not-cancellable", "The batch is " + b.status());
        }
        if (b.workflowInstanceId() != null) {
            workflow.cancelByOwner(b.workflowInstanceId(), "Mass change cancelled");
        }
        store.setStatus(batchId, "CANCELLED");
        return get(batchId);
    }

    /** Re-runs the FAILED rows of a finished batch (after fixes); the SKIPPED ones stay skipped. */
    @HrTransactional
    public BatchView rerun(UUID batchId) {
        Batch b = store.lock(batchId).orElseThrow(() -> ApiException.notFound("Mass change", batchId));
        requireLeScope(b);
        if (!"COMPLETED_WITH_ERRORS".equals(b.status())) {
            throw ApiException.conflict("mass-change-not-rerunnable", "Only a batch completed with errors is re-run");
        }
        store.retryFailed(batchId);
        store.setStatus(batchId, "APPROVED");
        runner.startAfterCommit(batchId);
        return get(batchId);
    }

    /** Per-row overrides of a FAILED row (e.g. the reorg target unit / position), applied at the next re-run. */
    @HrTransactional
    public ItemView fixItem(UUID batchId, UUID itemId, Map<String, UUID> target) {
        Batch b = store.find(batchId).orElseThrow(() -> ApiException.notFound("Mass change", batchId));
        requireLeScope(b);
        Item i = store.item(itemId).filter(x -> x.batchId().equals(batchId))
                .orElseThrow(() -> ApiException.notFound("Mass change row", itemId));
        if (!"FAILED".equals(i.status())) {
            throw ApiException.conflict("row-not-failed", "Only a failed row can be fixed");
        }
        Map<String, Object> merged = new LinkedHashMap<>(i.target());
        merged.putAll(template(target));
        store.setTarget(itemId, merged);
        return items(batchId, null, 0, Integer.MAX_VALUE).stream().filter(x -> x.id().equals(itemId)).findFirst()
                .orElseThrow();
    }

    @HrTransactional
    public ItemView skipItem(UUID batchId, UUID itemId) {
        Batch b = store.find(batchId).orElseThrow(() -> ApiException.notFound("Mass change", batchId));
        requireLeScope(b);
        Item i = store.item(itemId).filter(x -> x.batchId().equals(batchId))
                .orElseThrow(() -> ApiException.notFound("Mass change row", itemId));
        if (!"FAILED".equals(i.status())) {
            throw ApiException.conflict("row-not-failed", "Only a failed row can be skipped");
        }
        store.skip(itemId);
        if (store.progress(batchId).failed() == 0 && "COMPLETED_WITH_ERRORS".equals(b.status())) {
            store.finished(batchId, store.progress(batchId));
        }
        return items(batchId, null, 0, Integer.MAX_VALUE).stream().filter(x -> x.id().equals(itemId)).findFirst()
                .orElseThrow();
    }

    // ------------------------------------------------------------------------------------------------ queries

    @HrTransactional(readOnly = true)
    public BatchView get(UUID batchId) {
        Batch b = store.find(batchId).orElseThrow(() -> ApiException.notFound("Mass change", batchId));
        requireLeScope(b);
        return view(b, store.progress(batchId));
    }

    @HrTransactional(readOnly = true)
    public List<BatchView> list(String status) {
        List<BatchView> out = new ArrayList<>();
        for (Batch b : store.list(status, 200)) {
            if (inLeScope(b)) {
                out.add(view(b, store.progress(b.id())));
            }
        }
        return out;
    }

    @HrTransactional(readOnly = true)
    public List<ItemView> items(UUID batchId, String status, int offset, int limit) {
        Batch b = store.find(batchId).orElseThrow(() -> ApiException.notFound("Mass change", batchId));
        requireLeScope(b);
        List<Item> items = store.items(batchId, status, Math.max(0, offset), Math.min(Math.max(1, limit), 1000));
        Map<UUID, String[]> names = new HashMap<>();
        Map<UUID, String> decisionNos = new HashMap<>();
        if (!items.isEmpty()) {
            db.jdbc().sql("""
                            select e.id, e.employee_no, p.full_name from hr.employment e
                              join hr.person p on p.tenant_id = e.tenant_id and p.id = e.person_id
                             where e.tenant_id = :t and e.id in (:ids)""")
                    .param("t", tenant()).param("ids", items.stream().map(Item::employmentId).toList())
                    .query((rs, n) -> names.put(rs.getObject(1, UUID.class),
                            new String[] {rs.getString(2), rs.getString(3)})).list();
            List<UUID> decisions = items.stream().map(Item::decisionId).filter(java.util.Objects::nonNull).toList();
            if (!decisions.isEmpty()) {
                db.jdbc().sql("select id, decision_no from hr.decision where tenant_id = :t and id in (:ids)")
                        .param("t", tenant()).param("ids", decisions)
                        .query((rs, n) -> decisionNos.put(rs.getObject(1, UUID.class), rs.getString(2))).list();
            }
        }
        return items.stream().map(i -> {
            String[] nm = names.getOrDefault(i.employmentId(), new String[2]);
            return new ItemView(i.id(), i.employmentId(), nm[0], nm[1], i.target(), i.status(), i.errorCode(),
                    i.errorMessage(), i.assignmentId(), i.decisionId(), decisionNos.get(i.decisionId()), i.attempts(),
                    i.processedAt());
        }).toList();
    }

    // ------------------------------------------------------------------------------------------------ helpers

    /** Validated template: known keys only, ids only. */
    static Map<String, Object> template(Map<String, UUID> t) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (t == null) {
            return out;
        }
        for (var e : t.entrySet()) {
            if (!TEMPLATE_KEYS.contains(e.getKey())) {
                throw ApiException.unprocessable("invalid-template", "Unknown attribute " + e.getKey()
                        + "; allowed: " + TEMPLATE_KEYS);
            }
            out.put(e.getKey(), e.getValue() == null ? null : e.getValue().toString());
        }
        return out;
    }

    /**
     * The one legal entity of the employees; every one must exist, be live and be in the caller's scope of
     * {@code hr.assignment.update} on the effective date (one query).
     */
    private UUID legalEntityOf(Set<UUID> ids, LocalDate date) {
        var scope = access.scope(PeoplePermissions.ASSIGNMENT_UPDATE, date, "s");
        List<UUID[]> rows = new ArrayList<>();
        var spec = db.jdbc().sql("select e.id, e.legal_entity_id from " + EmployeeAccess.EMPLOYMENT_SCOPE_JOIN
                        + " where e.tenant_id = :t and e.id in (:ids) and e.status not in ('CANCELLED', 'TERMINATED')"
                        + " and " + scope.sql())
                .param("t", tenant()).param("ids", ids).param("asOf", date);
        for (var p : scope.params().entrySet()) {
            spec = spec.param(p.getKey(), p.getValue());
        }
        spec.query((rs, n) -> rows.add(new UUID[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)})).list();
        if (rows.size() != ids.size()) {
            throw ApiException.unprocessable("employees-out-of-scope", (ids.size() - rows.size())
                    + " of the selected employees do not exist, are not employed or are outside your scope");
        }
        Set<UUID> les = new LinkedHashSet<>();
        rows.forEach(r -> les.add(r[1]));
        if (les.size() != 1) {
            throw ApiException.unprocessable("mixed-legal-entities",
                    "A mass change covers employees of one legal entity (decisions are numbered per legal entity)");
        }
        return les.iterator().next();
    }

    private Batch requireMassChange(UUID batchId) {
        Batch b = store.lock(batchId).orElseThrow(() -> ApiException.notFound("Mass change", batchId));
        requireLeScope(b);
        if (!"MASS_CHANGE".equals(b.kind())) {
            throw ApiException.conflict("reorg-batch", "A reorg mapping run is driven by its Core package");
        }
        return b;
    }

    /** A batch is visible to users whose mass-change grant covers its legal entity (REORG: tenant-wide grant). */
    private boolean inLeScope(Batch b) {
        var scope = authz.scopeFor(PeoplePermissions.MASS_CHANGE_MANAGE, clock.today());
        return scope.tenantWide() || (b.legalEntityId() != null && scope.legalEntityIds().contains(b.legalEntityId()));
    }

    private void requireLeScope(Batch b) {
        if (!inLeScope(b)) {
            throw ApiException.notFound("Mass change", b.id());
        }
    }

    static BatchView view(Batch b, Progress p) {
        return new BatchView(b.id(), b.kind(), b.title(), b.legalEntityId(), b.reasonCode(), b.effectiveDate(),
                b.template(), b.signatoryName(), b.signatoryTitle(), b.comment(), b.status(), b.workflowInstanceId(),
                b.reorgPackageId(), b.reorgPackageCode(), p.total(), p.pending(), p.applied(), p.failed(),
                p.skipped(), b.runCount(), b.startedAt(), b.finishedAt(), b.createdAt());
    }
}
