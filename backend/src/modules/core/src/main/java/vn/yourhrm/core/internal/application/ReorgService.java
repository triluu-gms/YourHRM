package vn.yourhrm.core.internal.application;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;
import vn.yourhrm.core.api.CorePermissions;
import vn.yourhrm.core.api.Notifications;
import vn.yourhrm.core.api.Notifications.Recipients;
import vn.yourhrm.core.api.Notifications.SendRequest;
import vn.yourhrm.core.api.OrgUnitMembers;
import vn.yourhrm.core.api.ReorgMappings;
import vn.yourhrm.core.api.ReorgPackageStatusChanged;
import vn.yourhrm.core.internal.application.OrgUnitService.OrgUnitView;
import vn.yourhrm.core.internal.application.PositionService.PositionView;
import vn.yourhrm.core.internal.application.ReorgActivation.Simulation;
import vn.yourhrm.core.internal.application.ReorgStore.Change;
import vn.yourhrm.core.internal.application.ReorgStore.Mapping;
import vn.yourhrm.core.internal.application.ReorgStore.Pkg;
import vn.yourhrm.core.internal.infra.CoreJson;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;
import vn.yourhrm.shared.workflow.api.WorkflowService;
import vn.yourhrm.shared.workflow.api.WorkflowService.StartRequest;
import vn.yourhrm.shared.workflow.api.WorkflowService.StartResult;

/**
 * Reorganisation packages (P-02, BR-CORE-013..015; Dev1 core-p2): an HR admin drafts a package with an effective
 * date and its changes (create, rename, move, merge, split, dissolve, change manager / cost centre / attributes),
 * maps the positions and employees of merged / split / dissolved units to target units (BR-CORE-014), runs the impact
 * analysis, and submits it for approval through the workflow engine (process type {@code core.REORG}). Once approved,
 * the package is activated atomically on its effective date ({@link ReorgActivation}); People then moves the mapped
 * employees and reports back ({@link ReorgMappings#mappingCompleted}).
 *
 * <p>BR-CORE-015: a package effective before today needs {@code core.reorg.backdate} and a justification; the
 * payroll lock of the affected legal entities (C-16, IF-PAY-P-20) is recorded at submit and published with the
 * activation, so Payroll and T&amp;A reprocess the periods concerned.
 *
 * <p>Status: DRAFT → PENDING_APPROVAL → (APPROVED →) SCHEDULED → ACTIVATING (People mapping) → ACTIVE /
 * ACTIVATED_WITH_ERRORS; REJECTED and CANCELLED are final; a withdrawn approval returns to DRAFT.
 */
@Service
public class ReorgService implements ReorgMappings {

    private static final Pattern UNIT_CODE = Pattern.compile("^[A-Za-z0-9_.-]{1,32}$");
    private static final Pattern PACKAGE_CODE = Pattern.compile("^[A-Za-z0-9_.-]{1,40}$");
    static final Set<String> CHANGE_TYPES = Set.of("CREATE", "RENAME", "MOVE", "MERGE", "SPLIT", "DISSOLVE",
            "CHANGE_MANAGER", "CHANGE_COST_CENTRE", "CHANGE_ATTRIBUTES");
    static final Set<String> IN_FLIGHT = Set.of("PENDING_APPROVAL", "APPROVED", "SCHEDULED");
    private static final Set<String> ATTRIBUTE_KEYS = Set.of("code", "nameVi", "nameEn", "typeId", "legalEntityId",
            "locationId", "costCentreId", "managerUserId", "managerPositionId", "sortOrder", "closeSource");

    private final JdbcClient jdbc;
    private final ReorgStore store;
    private final ReorgActivation activation;
    private final OrgUnitService orgUnits;
    private final PositionService positions;
    private final AuthorizationService authz;
    private final ObjectProvider<OrgUnitMembers> members;
    private final ReorgPayrollLocks locks;
    private final ObjectProvider<WorkflowService> workflow;
    private final ObjectProvider<Notifications> notifications;
    private final ApplicationEventPublisher events;
    private final AuditLog audit;
    private final BusinessClock clock;
    private final CoreJson json;
    private final TransactionTemplate tx;

    public ReorgService(JdbcClient jdbc, ReorgStore store, ReorgActivation activation, OrgUnitService orgUnits,
            PositionService positions, AuthorizationService authz, ObjectProvider<OrgUnitMembers> members,
            ReorgPayrollLocks locks, ObjectProvider<WorkflowService> workflow,
            ObjectProvider<Notifications> notifications, ApplicationEventPublisher events, AuditLog audit,
            BusinessClock clock, CoreJson json, PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.store = store;
        this.activation = activation;
        this.orgUnits = orgUnits;
        this.positions = positions;
        this.authz = authz;
        this.members = members;
        this.locks = locks;
        this.workflow = workflow;
        this.notifications = notifications;
        this.events = events;
        this.audit = audit;
        this.clock = clock;
        this.json = json;
        this.tx = new TransactionTemplate(transactionManager);
    }

    // ------------------------------------------------------------------------------------------------ views

    public record PackageView(UUID id, String code, String name, String description, LocalDate effectiveDate,
            UUID legalEntityId, String legalEntityCode, boolean retro, String retroReason, String status,
            UUID workflowInstanceId, Map<String, Object> impactSummary, LocalDate payrollLockedThrough,
            Instant submittedAt, Instant decidedAt, Instant activatedAt, Instant mappingCompletedAt,
            Integer movedCount, Integer failedCount, String errorMessage, String cancelReason, Instant createdAt,
            UUID createdBy, int version, List<ChangeView> changes, List<MappingView> mappings) {
    }

    public record ChangeView(UUID id, int seqNo, String changeType, UUID orgUnitId, String orgUnitCode,
            String orgUnitName, UUID targetOrgUnitId, String targetCode, String targetName, UUID newParentId,
            String newParentCode, String newParentName, Map<String, Object> attributes, String status,
            String errorMessage) {
    }

    public record MappingView(UUID id, UUID changeId, String mappingType, UUID positionId, String positionCode,
            UUID employmentId, UUID assignmentKey, String employeeNo, String employeeName, UUID fromOrgUnitId,
            String fromOrgUnitCode, UUID toOrgUnitId, String toOrgUnitCode, UUID toPositionId, String toPositionCode,
            String status, String errorMessage) {
    }

    public record CreateRequest(String code, String name, String description, LocalDate effectiveDate,
            UUID legalEntityId) {
    }

    public record ChangeRequest(String changeType, UUID orgUnitId, UUID targetOrgUnitId, UUID newParentId,
            Map<String, Object> attributes) {
    }

    public record MappingRequest(String mappingType, UUID positionId, UUID employmentId, UUID assignmentKey,
            String employeeNo, String employeeName, UUID fromOrgUnitId, UUID toOrgUnitId, UUID toPositionId) {
    }

    /** The positions and employees of one closing unit, with their mapping (or the proposed target). */
    public record MappingCandidates(UUID orgUnitId, String orgUnitCode, String orgUnitName, String changeType,
            List<UUID> allowedTargets, UUID proposedTarget, List<PositionCandidate> positions,
            List<EmployeeCandidate> employees) {
    }

    public record PositionCandidate(UUID positionId, String code, String title, int holderCount, UUID mappedTo,
            boolean closesIfUnmapped) {
    }

    public record EmployeeCandidate(UUID employmentId, UUID assignmentKey, String employeeNo, String displayName,
            UUID positionId, UUID mappedTo, UUID mappedToPosition) {
    }

    /** Impact analysis (P-02 step 3) and validation of a package. */
    public record Impact(UUID packageId, LocalDate effectiveDate, boolean retro, LocalDate payrollLockedThrough,
            int affectedUnits, int affectedPositions, int affectedEmployees, int openRequisitions,
            int openWorkflowInstances, int scopedRoleAssignments, List<UnitImpact> units, List<Issue> issues,
            boolean valid) {
    }

    public record UnitImpact(UUID orgUnitId, String code, String name, String effect, int positions, int employees,
            int openRequisitions, int openWorkflowInstances, int roleAssignments) {
    }

    /** {@code severity}: BLOCKING (submit / activation refused) or WARNING. */
    public record Issue(String code, String severity, String message, UUID orgUnitId, Integer seqNo) {
    }

    // ------------------------------------------------------------------------------------------------ reads

    public List<PackageView> list(String status) {
        return tx.execute(s -> {
            List<PackageView> out = new ArrayList<>();
            for (Pkg p : store.list(status)) {
                if (canSee(p)) {
                    out.add(view(p, false));
                }
            }
            return out;
        });
    }

    public PackageView get(UUID id) {
        return tx.execute(s -> view(visible(id), true));
    }

    // ------------------------------------------------------------------------------------------------ drafting

    public PackageView create(CreateRequest r) {
        return tx.execute(s -> {
            TenantContext ctx = TenantContext.current();
            if (r.code() == null || !PACKAGE_CODE.matcher(r.code()).matches()) {
                throw ApiException.unprocessable("invalid-code", "Package code: letters, digits, _ . - (max 40)");
            }
            requireManage(r.legalEntityId());
            if (jdbc.sql("select exists (select 1 from core.reorg_package where tenant_id = :t and code = :c)")
                    .param("t", ctx.tenantId()).param("c", r.code()).query(Boolean.class).single()) {
                throw ApiException.conflict("reorg-code-taken", "A reorg package with code " + r.code() + " exists");
            }
            UUID id = Ids.newId();
            jdbc.sql("""
                            insert into core.reorg_package (tenant_id, id, code, name, description, effective_date,
                                   legal_entity_id, is_retro, status, created_by, updated_by)
                            values (:t, :id, :code, :name, :d, :eff, :le, :retro, 'DRAFT', :u, :u)""")
                    .param("t", ctx.tenantId()).param("id", id).param("code", r.code()).param("name", r.name())
                    .param("d", r.description()).param("eff", r.effectiveDate()).param("le", r.legalEntityId())
                    .param("retro", r.effectiveDate().isBefore(clock.today())).param("u", ctx.userAccountId())
                    .update();
            return view(store.find(id).orElseThrow(), true);
        });
    }

    public PackageView update(UUID id, CreateRequest r, int expectedVersion) {
        return tx.execute(s -> {
            Pkg p = draft(id, expectedVersion);
            if (!Objects.equals(p.legalEntityId(), r.legalEntityId())) {
                requireManage(r.legalEntityId());
            }
            jdbc.sql("""
                            update core.reorg_package set name = :name, description = :d, effective_date = :eff,
                                   legal_entity_id = :le, is_retro = :retro, impact_summary = null, updated_by = :u,
                                   version = version + 1
                             where tenant_id = :t and id = :id""")
                    .param("name", r.name()).param("d", r.description()).param("eff", r.effectiveDate())
                    .param("le", r.legalEntityId()).param("retro", r.effectiveDate().isBefore(clock.today()))
                    .param("u", TenantContext.current().userAccountId())
                    .param("t", TenantContext.current().tenantId()).param("id", id).update();
            return view(store.find(id).orElseThrow(), true);
        });
    }

    public PackageView addChange(UUID id, ChangeRequest r) {
        return tx.execute(s -> {
            Pkg p = draft(id, null);
            String type = r.changeType();
            if (type == null || !CHANGE_TYPES.contains(type)) {
                throw ApiException.unprocessable("invalid-change-type", "Change type must be one of " + CHANGE_TYPES);
            }
            Map<String, Object> attrs = new LinkedHashMap<>(r.attributes() == null ? Map.of() : r.attributes());
            if (!ATTRIBUTE_KEYS.containsAll(attrs.keySet())) {
                throw ApiException.unprocessable("unknown-attribute", "Allowed attributes: " + ATTRIBUTE_KEYS);
            }
            List<Change> changes = store.changes(id);
            Set<UUID> createdHere = new HashSet<>();
            changes.stream().filter(c -> "CREATE".equals(c.changeType())).forEach(c -> createdHere.add(c.targetOrgUnitId()));
            UUID unit = r.orgUnitId();
            UUID target = r.targetOrgUnitId();
            UUID parent = r.newParentId();
            switch (type) {
                case "CREATE" -> {
                    String code = ReorgActivation.text(attrs, "code");
                    if (code == null || !UNIT_CODE.matcher(code).matches()) {
                        throw ApiException.unprocessable("invalid-code", "Unit code: letters, digits, _ . - (max 32)");
                    }
                    require(ReorgActivation.text(attrs, "nameVi") != null && ReorgActivation.uuid(attrs, "typeId") != null,
                            "missing-attributes", "A new unit needs nameVi and typeId");
                    if (parent == null && ReorgActivation.uuid(attrs, "legalEntityId") == null && p.legalEntityId() == null) {
                        throw ApiException.unprocessable("missing-attributes", "A new root unit needs a legal entity");
                    }
                    unit = null;
                    target = orgUnits.reserveUnit(code);
                    createdHere.add(target);
                }
                case "RENAME" -> require(ReorgActivation.text(attrs, "nameVi") != null, "missing-attributes",
                        "A rename needs nameVi");
                case "MOVE" -> require(parent != null && !parent.equals(unit), "missing-parent",
                        "A move needs a new parent other than the unit itself");
                case "MERGE", "SPLIT" -> require(target != null && !target.equals(unit), "missing-target",
                        type + " needs a target unit other than the source");
                case "CHANGE_MANAGER" -> require(attrs.containsKey("managerUserId") || attrs.containsKey("managerPositionId"),
                        "missing-attributes", "A manager change needs managerUserId and/or managerPositionId");
                case "CHANGE_COST_CENTRE" -> require(attrs.containsKey("costCentreId"), "missing-attributes",
                        "A cost centre change needs costCentreId");
                case "CHANGE_ATTRIBUTES" -> require(!attrs.isEmpty(), "missing-attributes", "Nothing to change");
                default -> {
                }
            }
            if (!"CREATE".equals(type)) {
                require(unit != null, "missing-unit", type + " needs the org unit it changes");
                requireUnit(unit, p.effectiveDate(), createdHere);
                boolean closing = ReorgActivation.CLOSING.contains(type);
                for (Change c : changes) {
                    if (unit.equals(c.orgUnitId()) && closing && ReorgActivation.CLOSING.contains(c.changeType())
                            && !("SPLIT".equals(type) && "SPLIT".equals(c.changeType()))) {
                        throw ApiException.conflict("unit-already-closing", "The unit is already merged, split or "
                                + "dissolved by change " + c.seqNo());
                    }
                }
                if (closing && createdHere.contains(unit)) {
                    throw ApiException.unprocessable("invalid-source", "A unit created by the package cannot be closed by it");
                }
            }
            if (target != null && !"CREATE".equals(type)) {
                requireUnit(target, p.effectiveDate(), createdHere);
                UUID t = target;
                if (changes.stream().anyMatch(c -> t.equals(c.orgUnitId()) && ReorgActivation.CLOSING.contains(c.changeType()))) {
                    throw ApiException.unprocessable("invalid-target", "The target unit is closed by this package");
                }
            }
            if (parent != null) {
                requireUnit(parent, p.effectiveDate(), createdHere);
            }
            int seq = changes.stream().mapToInt(Change::seqNo).max().orElse(0) + 1;
            jdbc.sql("""
                            insert into core.reorg_change (tenant_id, id, reorg_package_id, seq_no, change_type, org_unit_id,
                                   target_org_unit_id, new_parent_id, new_attributes, created_by)
                            values (:t, :id, :p, :seq, :type, :unit, :target, :parent, cast(:attrs as jsonb), :u)""")
                    .param("t", TenantContext.current().tenantId()).param("id", Ids.newId()).param("p", id)
                    .param("seq", seq).param("type", type).param("unit", unit).param("target", target)
                    .param("parent", parent).param("attrs", json.write(attrs))
                    .param("u", TenantContext.current().userAccountId()).update();
            invalidateImpact(id);
            return view(store.find(id).orElseThrow(), true);
        });
    }

    public PackageView removeChange(UUID id, UUID changeId) {
        return tx.execute(s -> {
            draft(id, null);
            List<Change> changes = store.changes(id);
            Change c = changes.stream().filter(x -> x.id().equals(changeId)).findFirst()
                    .orElseThrow(() -> ApiException.notFound("Change", changeId));
            if ("CREATE".equals(c.changeType())) {
                UUID created = c.targetOrgUnitId();
                boolean referenced = changes.stream().anyMatch(x -> !x.id().equals(changeId)
                        && (created.equals(x.orgUnitId()) || created.equals(x.targetOrgUnitId())
                        || created.equals(x.newParentId())));
                if (referenced) {
                    throw ApiException.conflict("change-referenced", "Other changes of the package use the unit this "
                            + "change creates; remove them first");
                }
            }
            UUID tenant = TenantContext.current().tenantId();
            jdbc.sql("delete from core.reorg_mapping where tenant_id = :t and reorg_package_id = :p and reorg_change_id = :c")
                    .param("t", tenant).param("p", id).param("c", changeId).update();
            if (ReorgActivation.CLOSING.contains(c.changeType())
                    && changes.stream().noneMatch(x -> !x.id().equals(changeId) && c.orgUnitId().equals(x.orgUnitId())
                    && ReorgActivation.CLOSING.contains(x.changeType()))) {
                jdbc.sql("delete from core.reorg_mapping where tenant_id = :t and reorg_package_id = :p and from_org_unit_id = :u")
                        .param("t", tenant).param("p", id).param("u", c.orgUnitId()).update();
            }
            jdbc.sql("delete from core.reorg_change where tenant_id = :t and id = :c")
                    .param("t", tenant).param("c", changeId).update();
            if ("CREATE".equals(c.changeType())) {
                orgUnits.releaseReservedUnit(c.targetOrgUnitId());
            }
            invalidateImpact(id);
            return view(store.find(id).orElseThrow(), true);
        });
    }

    // ------------------------------------------------------------------------------------------------ mappings

    /** BR-CORE-014: the positions and employees of each merged / split / dissolved unit on the effective date. */
    public List<MappingCandidates> mappingCandidates(UUID id) {
        return tx.execute(s -> {
            Pkg p = visible(id);
            List<Change> changes = store.changes(id);
            Map<UUID, Mapping> byPosition = new HashMap<>();
            Map<UUID, Mapping> byEmployee = new HashMap<>();
            for (Mapping m : store.mappings(id)) {
                if ("POSITION".equals(m.mappingType())) {
                    byPosition.put(m.positionId(), m);
                } else {
                    byEmployee.put(m.employmentId(), m);
                }
            }
            OrgUnitMembers source = members.getIfAvailable(() -> OrgUnitMembers.NONE);
            List<MappingCandidates> out = new ArrayList<>();
            for (Map.Entry<UUID, List<Change>> e : ReorgActivation.closingSources(changes).entrySet()) {
                UUID unit = e.getKey();
                Optional<OrgUnitView> v = orgUnits.findAt(unit, p.effectiveDate());
                List<UUID> targets = allowedTargets(e.getValue());
                UUID proposed = targets.size() == 1 ? targets.getFirst() : null;
                List<PositionView> open = positions.openPositionsOf(unit, p.effectiveDate());
                Map<UUID, List<vn.yourhrm.core.api.PositionHolders.Holder>> held = positions.holderMap(
                        open.stream().map(PositionView::id).toList(), p.effectiveDate());
                List<PositionCandidate> pc = open.stream().map(pos -> {
                    Mapping m = byPosition.get(pos.id());
                    int holders = held.getOrDefault(pos.id(), List.of()).size();
                    return new PositionCandidate(pos.id(), pos.code(), pos.title(), holders,
                            m == null ? null : m.toOrgUnitId(), holders == 0);
                }).toList();
                List<EmployeeCandidate> ec = source.activeIn(unit, p.effectiveDate()).stream().map(mem -> {
                    Mapping m = byEmployee.get(mem.employmentId());
                    return new EmployeeCandidate(mem.employmentId(), mem.assignmentKey(), mem.employeeNo(),
                            mem.displayName(), mem.positionId(), m == null ? null : m.toOrgUnitId(),
                            m == null ? null : m.toPositionId());
                }).toList();
                out.add(new MappingCandidates(unit, v.map(OrgUnitView::code).orElse(null),
                        v.map(OrgUnitView::nameVi).orElse(null), e.getValue().getFirst().changeType(), targets,
                        proposed, pc, ec));
            }
            return out;
        });
    }

    /** Replaces the package's mappings (DRAFT only). */
    public PackageView saveMappings(UUID id, List<MappingRequest> requested) {
        return tx.execute(s -> {
            Pkg p = draft(id, null);
            List<Change> changes = store.changes(id);
            Map<UUID, List<Change>> closing = ReorgActivation.closingSources(changes);
            Set<UUID> closingUnits = closing.keySet();
            Set<UUID> createdHere = new HashSet<>();
            changes.stream().filter(c -> "CREATE".equals(c.changeType())).forEach(c -> createdHere.add(c.targetOrgUnitId()));
            UUID tenant = TenantContext.current().tenantId();
            jdbc.sql("delete from core.reorg_mapping where tenant_id = :t and reorg_package_id = :p")
                    .param("t", tenant).param("p", id).update();
            Set<UUID> seenPositions = new HashSet<>();
            Set<UUID> seenEmployees = new HashSet<>();
            Map<UUID, UUID> positionTargets = new HashMap<>();
            for (MappingRequest m : requested) {
                if ("POSITION".equals(m.mappingType()) && m.positionId() != null) {
                    positionTargets.put(m.positionId(), m.toOrgUnitId());
                }
            }
            for (MappingRequest m : requested) {
                require(m.fromOrgUnitId() != null && closingUnits.contains(m.fromOrgUnitId()), "invalid-mapping-source",
                        "A mapping must start from a unit the package merges, splits or dissolves");
                require(m.toOrgUnitId() != null && !closingUnits.contains(m.toOrgUnitId()), "invalid-mapping-target",
                        "The target of a mapping must be a unit that stays open");
                if (!createdHere.contains(m.toOrgUnitId())) {
                    requireUnit(m.toOrgUnitId(), p.effectiveDate(), createdHere);
                }
                UUID changeId = closing.get(m.fromOrgUnitId()).stream()
                        .filter(c -> m.toOrgUnitId().equals(c.targetOrgUnitId())).map(Change::id).findFirst()
                        .orElse(closing.get(m.fromOrgUnitId()).getFirst().id());
                if ("POSITION".equals(m.mappingType())) {
                    require(m.positionId() != null && seenPositions.add(m.positionId()), "invalid-mapping",
                            "A position mapping needs a position, once");
                    PositionView pos = positions.findAt(m.positionId(), p.effectiveDate()).orElseThrow(() ->
                            ApiException.unprocessable("invalid-mapping", "Position " + m.positionId()
                                    + " is not in effect on " + p.effectiveDate()));
                    require(m.fromOrgUnitId().equals(pos.orgUnitId()), "invalid-mapping",
                            "Position " + pos.code() + " does not belong to the source unit");
                } else if ("EMPLOYEE".equals(m.mappingType())) {
                    require(m.employmentId() != null && seenEmployees.add(m.employmentId()), "invalid-mapping",
                            "An employee mapping needs an employment, once");
                    if (m.toPositionId() != null) {
                        boolean movedThere = m.toOrgUnitId().equals(positionTargets.get(m.toPositionId()));
                        boolean openThere = positions.findAt(m.toPositionId(), p.effectiveDate())
                                .filter(x -> !"CLOSED".equals(x.status()) && m.toOrgUnitId().equals(x.orgUnitId()))
                                .isPresent();
                        require(movedThere || openThere, "invalid-mapping-position",
                                "The target position must be open in the target unit (or moved there by the package)");
                    }
                } else {
                    throw ApiException.unprocessable("invalid-mapping", "Mapping type must be POSITION or EMPLOYEE");
                }
                jdbc.sql("""
                                insert into core.reorg_mapping (tenant_id, id, reorg_package_id, reorg_change_id, mapping_type,
                                       position_id, employment_id, assignment_key, employee_no, employee_name,
                                       from_org_unit_id, to_org_unit_id, to_position_id, created_by)
                                values (:t, :id, :p, :c, :type, :pos, :emp, :ak, :no, :name, :from, :to, :topos, :u)""")
                        .param("t", tenant).param("id", Ids.newId()).param("p", id).param("c", changeId)
                        .param("type", m.mappingType()).param("pos", m.positionId()).param("emp", m.employmentId())
                        .param("ak", m.assignmentKey()).param("no", m.employeeNo()).param("name", m.employeeName())
                        .param("from", m.fromOrgUnitId()).param("to", m.toOrgUnitId()).param("topos", m.toPositionId())
                        .param("u", TenantContext.current().userAccountId()).update();
            }
            invalidateImpact(id);
            return view(store.find(id).orElseThrow(), true);
        });
    }

    /** Adds the default mapping (the single target of a merge / dissolve / one-way split) for everything unmapped. */
    public PackageView autoMap(UUID id) {
        List<MappingRequest> all = new ArrayList<>();
        List<MappingCandidates> candidates = mappingCandidates(id);
        for (MappingCandidates c : candidates) {
            for (PositionCandidate pc : c.positions()) {
                UUID to = pc.mappedTo() != null ? pc.mappedTo() : c.proposedTarget();
                if (to != null) {
                    all.add(new MappingRequest("POSITION", pc.positionId(), null, null, null, null, c.orgUnitId(), to, null));
                }
            }
            for (EmployeeCandidate ec : c.employees()) {
                UUID to = ec.mappedTo() != null ? ec.mappedTo() : c.proposedTarget();
                if (to != null) {
                    UUID toPosition = ec.mappedToPosition() != null ? ec.mappedToPosition()
                            : ec.mappedTo() == null && ec.positionId() != null && c.positions().stream()
                                    .anyMatch(pc -> pc.positionId().equals(ec.positionId())) ? ec.positionId() : null;
                    all.add(new MappingRequest("EMPLOYEE", null, ec.employmentId(), ec.assignmentKey(), ec.employeeNo(),
                            ec.displayName(), c.orgUnitId(), to, toPosition));
                }
            }
        }
        return saveMappings(id, all);
    }

    // ------------------------------------------------------------------------------------------------ impact

    /** P-02 step 3: impact analysis and validation (dry run); stores the summary on the package. */
    public Impact impact(UUID id) {
        Pkg p = tx.execute(s -> visible(id));
        Simulation sim = activation.simulate(id);
        Impact impact = tx.execute(s -> analyse(p, sim));
        if ("DRAFT".equals(p.status())) {
            tx.executeWithoutResult(s -> jdbc.sql("""
                            update core.reorg_package set impact_summary = cast(:j as jsonb)
                             where tenant_id = :t and id = :id""")
                    .param("j", json.write(summary(impact))).param("t", TenantContext.current().tenantId())
                    .param("id", id).update());
        }
        return impact;
    }

    private Impact analyse(Pkg p, Simulation sim) {
        UUID tenant = TenantContext.current().tenantId();
        LocalDate e = p.effectiveDate();
        List<Change> changes = store.changes(p.id());
        List<Mapping> mappings = store.mappings(p.id());
        List<Issue> issues = new ArrayList<>();
        if (changes.isEmpty()) {
            issues.add(new Issue("no-changes", "BLOCKING", "The package has no changes", null, null));
        }
        // effects per unit
        Map<UUID, String> effect = new LinkedHashMap<>();
        for (Change c : changes) {
            if ("CREATE".equals(c.changeType())) {
                effect.put(c.targetOrgUnitId(), "CREATE");
            } else {
                effect.merge(c.orgUnitId(), c.changeType(), (a, b) -> a.contains(b) ? a : a + "," + b);
                if (c.targetOrgUnitId() != null) {
                    effect.putIfAbsent(c.targetOrgUnitId(), "TARGET");
                }
                if (c.newParentId() != null) {
                    effect.putIfAbsent(c.newParentId(), "NEW_PARENT");
                }
            }
        }
        if (sim.applied() != null) {
            for (UUID moved : sim.applied().moved) {
                effect.putIfAbsent(moved, "MOVED_WITH_PARENT");
            }
        }
        // conflicts with other in-flight packages on the same units (P-02 exception c)
        Set<UUID> touched = new LinkedHashSet<>(effect.keySet());
        if (!touched.isEmpty()) {
            jdbc.sql("""
                            select distinct p.code, coalesce(c.org_unit_id, c.target_org_unit_id) as unit
                              from core.reorg_package p
                              join core.reorg_change c on c.tenant_id = p.tenant_id and c.reorg_package_id = p.id
                             where p.tenant_id = :t and p.id <> :id and p.status in ('PENDING_APPROVAL','APPROVED','SCHEDULED')
                               and (c.org_unit_id in (:units) or c.target_org_unit_id in (:units))""")
                    .param("t", tenant).param("id", p.id()).param("units", List.copyOf(touched))
                    .query((rs, n) -> issues.add(new Issue("conflicting-package", "BLOCKING",
                            "Package " + rs.getString(1) + " (in approval or scheduled) changes the same unit",
                            rs.getObject(2, UUID.class), null)))
                    .list();
        }
        // mappings (BR-CORE-014)
        Map<UUID, List<Change>> closing = ReorgActivation.closingSources(changes);
        Set<UUID> mappedPositions = new HashSet<>();
        Set<UUID> mappedEmployees = new HashSet<>();
        for (Mapping m : mappings) {
            if ("POSITION".equals(m.mappingType())) {
                mappedPositions.add(m.positionId());
            } else {
                mappedEmployees.add(m.employmentId());
            }
        }
        OrgUnitMembers source = members.getIfAvailable(() -> OrgUnitMembers.NONE);
        Map<UUID, Integer> employeesPerUnit = new HashMap<>();
        Map<UUID, Integer> positionsPerUnit = new HashMap<>();
        Set<UUID> affectedPositions = new HashSet<>();
        int employees = 0;
        for (UUID unit : effect.keySet()) {
            if (effect.get(unit).equals("CREATE")) {
                continue;
            }
            List<OrgUnitMembers.Member> mem = source.activeIn(unit, e);
            employeesPerUnit.put(unit, mem.size());
            employees += mem.size();
            List<PositionView> open = positions.openPositionsOf(unit, e);
            positionsPerUnit.put(unit, open.size());
            open.forEach(x -> affectedPositions.add(x.id()));
            if (closing.containsKey(unit)) {
                for (OrgUnitMembers.Member m : mem) {
                    if (!mappedEmployees.contains(m.employmentId())) {
                        issues.add(new Issue("unmapped-employee", "BLOCKING", "Employee "
                                + (m.employeeNo() == null ? m.employmentId() : m.employeeNo())
                                + " of a closing unit has no target unit", unit, null));
                    }
                }
                Map<UUID, List<vn.yourhrm.core.api.PositionHolders.Holder>> held = positions.holderMap(
                        open.stream().map(PositionView::id).toList(), e);
                for (PositionView pos : open) {
                    if (mappedPositions.contains(pos.id())) {
                        continue;
                    }
                    boolean occupied = !held.getOrDefault(pos.id(), List.of()).isEmpty();
                    issues.add(occupied
                            ? new Issue("unmapped-occupied-position", "BLOCKING", "Position " + pos.code()
                                    + " has holders but no target unit", unit, null)
                            : new Issue("position-will-close", "WARNING", "Empty position " + pos.code()
                                    + " is not mapped and will be closed", unit, null));
                }
            }
        }
        // retro and payroll lock (BR-CORE-015)
        boolean retro = e.isBefore(clock.today());
        LocalDate lockedThrough = locks.lockedThrough(p, changes);
        if (retro) {
            issues.add(new Issue("retro", "WARNING", "The package is effective before today: it needs "
                    + CorePermissions.REORG_BACKDATE + " and a justification; payroll and attendance are notified",
                    null, null));
        }
        if (ReorgPayrollLocks.crosses(e, lockedThrough)) {
            // CORE-P2-04: a package crossing a locked payroll period is refused; Payroll must unlock it first
            issues.add(new Issue(ReorgPayrollLocks.LOCKED, "BLOCKING", "Payroll of an affected legal entity is locked "
                    + "through " + lockedThrough + "; unlock the payroll period before this package can take effect",
                    null, null));
        }
        // dry run
        if (sim.error() != null) {
            issues.add(new Issue(sim.error().code(), "BLOCKING", sim.error().getMessage(), null, sim.failedSeqNo()));
        }
        // later planned versions of changed units still apply after the package
        for (UUID unit : effect.keySet()) {
            jdbc.sql("""
                            select min(valid_from) from core.org_unit_version
                             where tenant_id = :t and org_unit_id = :u and valid_from > :d""")
                    .param("t", tenant).param("u", unit).param("d", e).query(LocalDate.class).optional()
                    .filter(Objects::nonNull)
                    .ifPresent(d -> issues.add(new Issue("later-version-exists", "WARNING",
                            "A change of this unit is already planned from " + d + "; it still applies after the package",
                            unit, null)));
        }
        // recruitment, workflow, data scope
        List<UUID> units = List.copyOf(effect.keySet());
        Map<UUID, Integer> requisitions = countBy("""
                        select org_unit_id, count(*) from core.ext_rec_requisition
                         where tenant_id = :t and org_unit_id in (:units) and status in ('APPROVED', 'ON_HOLD')
                         group by org_unit_id""", tenant, units);
        // re-resolved after activation by WorkflowReresolutionService (core.ReorgActivated, BR-CORE-058)
        Map<UUID, Integer> workflows = countBy("""
                        select org_unit_id, count(*) from core.workflow_instance
                         where tenant_id = :t and org_unit_id in (:units)
                           and status in ('IN_PROGRESS', 'RETURNED', 'INFO_REQUESTED')
                         group by org_unit_id""", tenant, units);
        Map<UUID, Integer> grants = new HashMap<>();
        if (!units.isEmpty()) {
            jdbc.sql("""
                            select u.id, count(*) from core.role_assignment a
                              cross join lateral unnest(a.scope_ids) as u(id)
                             where a.tenant_id = :t and a.scope_type = 'ORG_UNIT' and u.id in (:units)
                               and (a.valid_to is null or a.valid_to > :d)
                             group by u.id""")
                    .param("t", tenant).param("units", units).param("d", e)
                    .query((rs, n) -> grants.put(rs.getObject(1, UUID.class), rs.getInt(2))).list();
        }
        for (UUID unit : closing.keySet()) {
            if (grants.getOrDefault(unit, 0) > 0) {
                issues.add(new Issue("scope-on-closing-unit", "WARNING", grants.get(unit)
                        + " role assignment(s) are scoped to a unit that closes; review them", unit, null));
            }
        }
        List<UnitImpact> unitImpacts = new ArrayList<>();
        for (Map.Entry<UUID, String> en : effect.entrySet()) {
            UUID unit = en.getKey();
            Optional<OrgUnitView> v = orgUnits.findAt(unit, e.minusDays(1)).or(() -> orgUnits.findAt(unit, e));
            String code = v.map(OrgUnitView::code).orElseGet(() -> unitCode(unit));
            String name = v.map(OrgUnitView::nameVi).orElseGet(() -> changes.stream()
                    .filter(c -> unit.equals(c.targetOrgUnitId()) && "CREATE".equals(c.changeType()))
                    .map(c -> ReorgActivation.text(c.attributes(), "nameVi")).findFirst().orElse(null));
            unitImpacts.add(new UnitImpact(unit, code, name, en.getValue(), positionsPerUnit.getOrDefault(unit, 0),
                    employeesPerUnit.getOrDefault(unit, 0), requisitions.getOrDefault(unit, 0),
                    workflows.getOrDefault(unit, 0), grants.getOrDefault(unit, 0)));
        }
        boolean valid = issues.stream().noneMatch(i -> "BLOCKING".equals(i.severity()));
        return new Impact(p.id(), e, retro, lockedThrough, effect.size(), affectedPositions.size(), employees,
                requisitions.values().stream().mapToInt(Integer::intValue).sum(),
                workflows.values().stream().mapToInt(Integer::intValue).sum(),
                grants.values().stream().mapToInt(Integer::intValue).sum(), unitImpacts, issues, valid);
    }

    private Map<UUID, Integer> countBy(String sql, UUID tenant, List<UUID> units) {
        Map<UUID, Integer> out = new HashMap<>();
        if (units.isEmpty()) {
            return out;
        }
        jdbc.sql(sql).param("t", tenant).param("units", units)
                .query((rs, n) -> out.put(rs.getObject(1, UUID.class), rs.getInt(2))).list();
        return out;
    }

    /** The latest locked payroll day over the legal entities the package touches (C-16). */
    private static Map<String, Object> summary(Impact i) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("affectedUnits", i.affectedUnits());
        m.put("affectedPositions", i.affectedPositions());
        m.put("affectedEmployees", i.affectedEmployees());
        m.put("openRequisitions", i.openRequisitions());
        m.put("openWorkflowInstances", i.openWorkflowInstances());
        m.put("scopedRoleAssignments", i.scopedRoleAssignments());
        m.put("blockingIssues", i.issues().stream().filter(x -> "BLOCKING".equals(x.severity())).count());
        m.put("warnings", i.issues().stream().filter(x -> "WARNING".equals(x.severity())).count());
        m.put("retro", i.retro());
        m.put("payrollLockedThrough", i.payrollLockedThrough() == null ? null : i.payrollLockedThrough().toString());
        m.put("computedAt", Instant.now().toString());
        return m;
    }

    // ------------------------------------------------------------------------------------------------ approval

    /**
     * Submits a draft for approval (P-02 step 4). Refused while the impact analysis has blocking issues; a retro
     * package needs {@code core.reorg.backdate} and {@code retroReason} (BR-CORE-015).
     */
    public PackageView submit(UUID id, String retroReason, int expectedVersion) {
        Pkg before = tx.execute(s -> draft(id, expectedVersion));
        boolean retro = before.effectiveDate().isBefore(clock.today());
        if (retro) {
            if (before.legalEntityId() == null
                    || !authz.can(CorePermissions.REORG_BACKDATE, new AuthorizationTarget.LegalEntity(before.legalEntityId()),
                    clock.today())) {
                throw new ApiException(HttpStatus.FORBIDDEN, "reorg-backdate-forbidden", "A package effective before "
                        + "today needs " + CorePermissions.REORG_BACKDATE + " (BR-CORE-015)");
            }
            if (retroReason == null || retroReason.isBlank()) {
                throw ApiException.unprocessable("retro-reason-required", "Explain why the package is retroactive");
            }
        }
        // CORE-P2-04: crossing a locked payroll period is a conflict with Payroll's state (409), not a package error
        tx.executeWithoutResult(s -> locks.requireUnlocked(before, store.changes(id)));
        Impact impact = impact(id);
        if (!impact.valid()) {
            throw ApiException.unprocessable("reorg-not-valid", "The package has blocking issues",
                    Map.of("issues", impact.issues().stream().filter(i -> "BLOCKING".equals(i.severity()))
                            .map(i -> Map.of("code", i.code(), "message", i.message())).toList()));
        }
        return tx.execute(s -> {
            UUID tenant = TenantContext.current().tenantId();
            Pkg p = draft(id, null);
            if (p.version() != before.version()) {
                throw ApiException.conflict("stale-version", "The package changed while it was analysed; retry");
            }
            jdbc.sql("""
                            update core.reorg_package
                               set status = 'PENDING_APPROVAL', is_retro = :retro, retro_reason = :reason,
                                   payroll_locked_through = :locked, impact_summary = cast(:j as jsonb),
                                   submitted_at = now(), submitted_by = :u, error_message = null,
                                   updated_by = :u, version = version + 1
                             where tenant_id = :t and id = :id""")
                    .param("retro", retro).param("reason", retro ? retroReason.trim() : null)
                    .param("locked", impact.payrollLockedThrough()).param("j", json.write(summary(impact)))
                    .param("u", TenantContext.current().userAccountId()).param("t", tenant).param("id", id).update();
            events.publishEvent(new ReorgPackageStatusChanged(tenant, id, p.code(), "DRAFT", "PENDING_APPROVAL",
                    p.effectiveDate(), null, null));
            audit.record(new BusinessAction("REORG_SUBMIT", "core", "reorg_package", id, p.legalEntityId(),
                    Map.of("code", p.code(), "retro", String.valueOf(retro), "effectiveDate", p.effectiveDate().toString())));
            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("code", p.code());
            summary.put("name", p.name());
            summary.put("effectiveDate", p.effectiveDate().toString());
            summary.put("retro", retro);
            summary.put("changeCount", store.changes(id).size());
            summary.put("affectedUnits", impact.affectedUnits());
            summary.put("affectedEmployees", impact.affectedEmployees());
            summary.put("affectedPositions", impact.affectedPositions());
            summary.put("openRequisitions", impact.openRequisitions());
            Map<String, Object> conditions = new LinkedHashMap<>();
            conditions.put("legalEntityId", p.legalEntityId() == null ? null : p.legalEntityId().toString());
            conditions.put("retro", retro);
            conditions.put("changeCount", store.changes(id).size());
            conditions.put("affectedEmployees", impact.affectedEmployees());
            conditions.put("hasDissolution", store.changes(id).stream().anyMatch(c -> "DISSOLVE".equals(c.changeType())));
            conditions.values().removeIf(Objects::isNull);
            int version = store.find(id).orElseThrow().version();
            StartResult started = workflow.getObject().start(new StartRequest(PositionCatalogues.PROCESS_REORG,
                    PositionCatalogues.SUBJECT_REORG, id, version, "reorg:" + id + ":" + version, null, null,
                    p.legalEntityId(), null, null, null, summary, conditions, Map.of()));
            jdbc.sql("update core.reorg_package set workflow_instance_id = :w where tenant_id = :t and id = :id")
                    .param("w", started.instanceId()).param("t", tenant).param("id", id).update();
            if ("APPROVED".equals(started.status())) {
                // CORE-P2-01/02: a Tenant Owner submitter approved its step(s) themself in the engine (SELF_APPROVE
                // trail entry + WORKFLOW_SELF_APPROVE audit). WorkflowCompleted was already handled inside start();
                // applyOutcome is idempotent and only makes sure the package is SCHEDULED (activated after commit
                // when due) before the response.
                applyOutcome(id, "APPROVED");
            }
            return view(store.find(id).orElseThrow(), true);
        });
    }

    /**
     * Applies the outcome of {@code core.REORG} (in the transaction of the deciding action). APPROVED schedules the
     * package and, when its date has come, activates it right after commit; REJECTED is final; WITHDRAWN returns it to
     * DRAFT; CANCELLED cancels it.
     */
    Map<String, Object> applyOutcome(UUID id, String outcome) {
        UUID tenant = TenantContext.current().tenantId();
        Pkg p = store.lock(id);
        if (!"PENDING_APPROVAL".equals(p.status())) {
            return Map.of("status", p.status(), "ignored", true); // stale or repeated callback
        }
        String next = switch (outcome) {
            case "APPROVED" -> "SCHEDULED";
            case "REJECTED" -> "REJECTED";
            case "WITHDRAWN" -> "DRAFT";
            default -> "CANCELLED";
        };
        jdbc.sql("""
                        update core.reorg_package
                           set status = :s, decided_at = case when :s in ('SCHEDULED','REJECTED') then now() end,
                               scheduled_at = case when :s = 'SCHEDULED' then now() end,
                               workflow_instance_id = case when :s = 'DRAFT' then null else workflow_instance_id end,
                               version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("s", next).param("t", tenant).param("id", id).update();
        if (Set.of("REJECTED", "CANCELLED").contains(next)) {
            releaseReservations(id);
        }
        if ("SCHEDULED".equals(next)) {
            events.publishEvent(new ReorgPackageStatusChanged(tenant, id, p.code(), p.status(), "APPROVED",
                    p.effectiveDate(), null, null));
        }
        events.publishEvent(new ReorgPackageStatusChanged(tenant, id, p.code(), "SCHEDULED".equals(next) ? "APPROVED"
                : p.status(), next, p.effectiveDate(), null, null));
        notifyDecided(p, outcome);
        if ("SCHEDULED".equals(next) && !p.effectiveDate().isAfter(clock.today())) {
            activateAfterCommit(id);
        }
        return Map.of("status", next);
    }

    private void activateAfterCommit(UUID id) {
        TenantContext ctx = TenantContext.current();
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            return; // the daily job picks it up
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    TenantContext.runWith(ctx, () -> activation.activate(id));
                } catch (RuntimeException ex) {
                    // kept SCHEDULED with its error; the daily job or "activate now" retries
                }
            }
        });
    }

    private void notifyDecided(Pkg p, String outcome) {
        Notifications n = notifications.getIfAvailable();
        if (n == null || p.createdBy() == null || "WITHDRAWN".equals(outcome)) {
            return;
        }
        n.send(new SendRequest(PositionCatalogues.REORG_DECIDED, "core", Recipients.users(p.createdBy()),
                Map.of("code", p.code(), "name", p.name(), "outcome", outcome), "core.reorg_package", p.id(),
                "/core/reorg-packages/" + p.id(), "reorg-decided:" + p.id() + ":" + outcome, null));
    }

    /** Cancels a package not yet activated (an open approval is cancelled too). */
    public PackageView cancel(UUID id, String reason, int expectedVersion) {
        if (reason == null || reason.isBlank()) {
            throw ApiException.unprocessable("reason-required", "A cancellation needs a reason");
        }
        return tx.execute(s -> {
            Pkg p = store.lock(id);
            requireManage(p.legalEntityId());
            if (p.version() != expectedVersion) {
                throw ApiException.conflict("stale-version", "The package was changed; reload and retry");
            }
            if (!"DRAFT".equals(p.status()) && !IN_FLIGHT.contains(p.status())) {
                throw ApiException.conflict("reorg-not-cancellable", "A package in status " + p.status()
                        + " cannot be cancelled");
            }
            UUID tenant = TenantContext.current().tenantId();
            jdbc.sql("""
                            update core.reorg_package set status = 'CANCELLED', cancel_reason = :r, updated_by = :u,
                                   version = version + 1
                             where tenant_id = :t and id = :id""")
                    .param("r", reason.trim()).param("u", TenantContext.current().userAccountId())
                    .param("t", tenant).param("id", id).update();
            if ("PENDING_APPROVAL".equals(p.status()) && p.workflowInstanceId() != null) {
                workflow.getObject().cancelByOwner(p.workflowInstanceId(), reason.trim());
            }
            releaseReservations(id);
            events.publishEvent(new ReorgPackageStatusChanged(tenant, id, p.code(), p.status(), "CANCELLED",
                    p.effectiveDate(), null, null));
            audit.record(new BusinessAction("REORG_CANCEL", "core", "reorg_package", id, p.legalEntityId(),
                    Map.of("code", p.code(), "previousStatus", p.status())));
            return view(store.find(id).orElseThrow(), true);
        });
    }

    /** Activates an approved package whose date has come now (retry after a failed scheduled activation). */
    public PackageView activateNow(UUID id) {
        Pkg p = tx.execute(s -> visible(id));
        tx.executeWithoutResult(s -> requireManage(p.legalEntityId()));
        activation.activate(id);
        return get(id);
    }

    /** Effective-date job entry point (NFR-CORE-015): activates the due packages of the current tenant. */
    public int activateDue(LocalDate day) {
        return activation.activateDue(day);
    }

    // ------------------------------------------------------------------------------------------------ ReorgMappings

    @Override
    public List<EmployeeMapping> employeeMappings(UUID packageId) {
        return tx.execute(s -> {
            Pkg p = store.find(packageId).orElseThrow(() -> ApiException.notFound("Reorg package", packageId));
            return store.mappings(packageId).stream().filter(m -> "EMPLOYEE".equals(m.mappingType()))
                    .map(m -> new EmployeeMapping(m.id(), m.employmentId(), m.assignmentKey(), m.fromOrgUnitId(),
                            m.toOrgUnitId(), m.toPositionId(), p.effectiveDate(), m.status()))
                    .toList();
        });
    }

    @Override
    public void mappingCompleted(UUID packageId, int moved, List<Failure> failures) {
        mappingCompleted(packageId, moved, failures, null, null);
    }

    /**
     * People's report of a package's employee mapping (BR-CORE-014; CORE-P2-40). The first report completes an
     * ACTIVATING package (ACTIVE, or ACTIVATED_WITH_ERRORS when anything failed). People reports again after HR fixed
     * rows and re-ran its batch; each report is the batch's whole state. On a package ACTIVATED_WITH_ERRORS a repeat
     * report moves the mappings People no longer lists as failed from FAILED to APPLIED (never back: a stale report
     * cannot undo a fix) and refreshes the error of those still failing; once no failure remains the package becomes
     * ACTIVE ({@code core.ReorgPackageStatusChanged}, audit {@code REORG_MAPPING_RERUN}). A report that changes
     * nothing (the same run delivered twice, through the API and the bus event) does nothing; an ACTIVE package
     * ignores every report.
     *
     * @param batchId People's batch id (diagnostics, audit), may be null
     * @param eventId the bus event id (diagnostics, audit), may be null; the bus consumer dedupes by it
     */
    public void mappingCompleted(UUID packageId, int moved, List<Failure> failures, UUID batchId, UUID eventId) {
        tx.executeWithoutResult(s -> {
            Pkg p = store.lock(packageId);
            List<Failure> reported = failures == null ? List.of() : failures;
            if ("ACTIVATING".equals(p.status())) {
                firstMappingReport(p, moved, reported, batchId, eventId);
            } else if ("ACTIVATED_WITH_ERRORS".equals(p.status())) {
                repeatedMappingReport(p, moved, reported, batchId, eventId);
            }
            // otherwise idempotent: already ACTIVE (or not activated)
        });
    }

    private void firstMappingReport(Pkg p, int moved, List<Failure> reported, UUID batchId, UUID eventId) {
        UUID tenant = TenantContext.current().tenantId();
        Map<UUID, String> failed = failedByEmployment(reported);
        for (Mapping m : store.mappings(p.id())) {
            if (!"EMPLOYEE".equals(m.mappingType())) {
                continue;
            }
            String error = failed.get(m.employmentId());
            jdbc.sql("""
                            update core.reorg_mapping set status = :s, error_message = :e,
                                   applied_at = case when :s = 'APPLIED' then now() end
                             where tenant_id = :t and id = :id""")
                    .param("s", error == null ? "APPLIED" : "FAILED").param("e", error).param("t", tenant)
                    .param("id", m.id()).update();
        }
        String next = reported.isEmpty() ? "ACTIVE" : "ACTIVATED_WITH_ERRORS";
        jdbc.sql("""
                        update core.reorg_package set status = :s, mapping_completed_at = now(), moved_count = :m,
                               failed_count = :f, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("s", next).param("m", moved).param("f", reported.size()).param("t", tenant)
                .param("id", p.id()).update();
        audit.record(new BusinessAction("REORG_MAPPING_COMPLETE", "core", "reorg_package", p.id(), p.legalEntityId(),
                mappingAuditDetails(p, next, moved, reported.size(), 0, batchId, eventId)));
        events.publishEvent(new ReorgPackageStatusChanged(tenant, p.id(), p.code(), p.status(), next,
                p.effectiveDate(), moved, reported.size()));
    }

    private void repeatedMappingReport(Pkg p, int moved, List<Failure> reported, UUID batchId, UUID eventId) {
        UUID tenant = TenantContext.current().tenantId();
        Map<UUID, String> failed = failedByEmployment(reported);
        // failures without an employment id (count-only reports) cannot be matched to mappings: keep them as they are
        boolean anonymous = reported.stream().anyMatch(f -> f.employmentId() == null);
        int fixed = 0;
        int remaining = 0;
        boolean errorsChanged = false;
        for (Mapping m : store.mappings(p.id())) {
            if (!"EMPLOYEE".equals(m.mappingType()) || !"FAILED".equals(m.status())) {
                continue;
            }
            String error = failed.get(m.employmentId());
            if (error == null && !anonymous) {
                jdbc.sql("""
                                update core.reorg_mapping set status = 'APPLIED', error_message = null, applied_at = now()
                                 where tenant_id = :t and id = :id""")
                        .param("t", tenant).param("id", m.id()).update();
                fixed++;
            } else {
                remaining++;
                if (error != null && !error.equals(m.errorMessage())) {
                    jdbc.sql("update core.reorg_mapping set error_message = :e where tenant_id = :t and id = :id")
                            .param("e", error).param("t", tenant).param("id", m.id()).update();
                    errorsChanged = true;
                }
            }
        }
        int failedNow = anonymous ? Math.max(remaining, reported.size()) : remaining;
        int movedNow = Math.max(moved, p.movedCount() == null ? 0 : p.movedCount());
        boolean countsChanged = p.failedCount() == null || p.failedCount() != failedNow
                || p.movedCount() == null || p.movedCount() != movedNow;
        if (fixed == 0 && !errorsChanged && !countsChanged) {
            return; // the same report again (API reply and bus event of one run, or a redelivery)
        }
        String next = failedNow == 0 ? "ACTIVE" : "ACTIVATED_WITH_ERRORS";
        jdbc.sql("""
                        update core.reorg_package set status = :s, mapping_completed_at = now(), moved_count = :m,
                               failed_count = :f, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("s", next).param("m", movedNow).param("f", failedNow).param("t", tenant)
                .param("id", p.id()).update();
        audit.record(new BusinessAction("REORG_MAPPING_RERUN", "core", "reorg_package", p.id(), p.legalEntityId(),
                mappingAuditDetails(p, next, movedNow, failedNow, fixed, batchId, eventId)));
        if (!next.equals(p.status())) {
            events.publishEvent(new ReorgPackageStatusChanged(tenant, p.id(), p.code(), p.status(), next,
                    p.effectiveDate(), movedNow, failedNow));
        }
    }

    private static Map<UUID, String> failedByEmployment(List<Failure> reported) {
        Map<UUID, String> failed = new HashMap<>();
        for (Failure f : reported) {
            if (f.employmentId() != null) {
                failed.put(f.employmentId(), f.error() == null ? "failed" : f.error());
            }
        }
        return failed;
    }

    private static Map<String, String> mappingAuditDetails(Pkg p, String status, int moved, int failed, int fixed,
            UUID batchId, UUID eventId) {
        Map<String, String> d = new LinkedHashMap<>();
        d.put("code", p.code());
        d.put("previousStatus", p.status());
        d.put("status", status);
        d.put("moved", String.valueOf(moved));
        d.put("failed", String.valueOf(failed));
        d.put("fixed", String.valueOf(fixed));
        if (batchId != null) {
            d.put("batchId", batchId.toString());
        }
        if (eventId != null) {
            d.put("eventId", eventId.toString());
        }
        return d;
    }

    // ------------------------------------------------------------------------------------------------ helpers

    private void releaseReservations(UUID id) {
        for (Change c : store.changes(id)) {
            if ("CREATE".equals(c.changeType())) {
                orgUnits.releaseReservedUnit(c.targetOrgUnitId());
            }
        }
    }

    private void invalidateImpact(UUID id) {
        jdbc.sql("""
                        update core.reorg_package set impact_summary = null, updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("u", TenantContext.current().userAccountId()).param("t", TenantContext.current().tenantId())
                .param("id", id).update();
    }

    private static List<UUID> allowedTargets(List<Change> changes) {
        List<UUID> out = new ArrayList<>();
        for (Change c : changes) {
            if (c.targetOrgUnitId() != null && !out.contains(c.targetOrgUnitId())) {
                out.add(c.targetOrgUnitId());
            }
        }
        return out;
    }

    /** A unit the package may reference: in scope on the date, or created by the package. */
    private void requireUnit(UUID unit, LocalDate e, Set<UUID> createdHere) {
        if (createdHere.contains(unit)) {
            return;
        }
        Optional<OrgUnitView> v = orgUnits.findAt(unit, e);
        if (v.isEmpty() || "CLOSED".equals(v.get().status())
                || !authz.can(CorePermissions.REORG_MANAGE, new AuthorizationTarget.OrgUnit(unit), e)) {
            throw ApiException.unprocessable("invalid-org-unit", "Org unit " + unit
                    + " is not active on " + e + " or not in your scope");
        }
    }

    private String unitCode(UUID unit) {
        return jdbc.sql("select code from core.org_unit where tenant_id = :t and id = :id")
                .param("t", TenantContext.current().tenantId()).param("id", unit).query(String.class).optional()
                .orElse(null);
    }

    private static void require(boolean ok, String code, String message) {
        if (!ok) {
            throw ApiException.unprocessable(code, message);
        }
    }

    private void requireManage(UUID legalEntityId) {
        if (legalEntityId == null) {
            throw ApiException.unprocessable("missing-legal-entity", "A package belongs to a legal entity");
        }
        if (!authz.can(CorePermissions.REORG_MANAGE, new AuthorizationTarget.LegalEntity(legalEntityId), clock.today())) {
            throw ApiException.notFound("Legal entity", legalEntityId);
        }
    }

    private boolean canSee(Pkg p) {
        return p.legalEntityId() == null ? authz.hasTenantWidePermission(CorePermissions.REORG_VIEW)
                : authz.can(CorePermissions.REORG_VIEW, new AuthorizationTarget.LegalEntity(p.legalEntityId()),
                clock.today());
    }

    private Pkg visible(UUID id) {
        Pkg p = store.find(id).orElseThrow(() -> ApiException.notFound("Reorg package", id));
        if (!canSee(p)) {
            throw ApiException.notFound("Reorg package", id);
        }
        return p;
    }

    /** The package locked, in DRAFT, managed by the caller, at the expected version (null = no check). */
    private Pkg draft(UUID id, Integer expectedVersion) {
        Pkg p = store.lock(id);
        if (!canSee(p)) {
            throw ApiException.notFound("Reorg package", id);
        }
        requireManage(p.legalEntityId());
        if (!"DRAFT".equals(p.status())) {
            throw ApiException.conflict("reorg-not-draft", "Package " + p.code() + " is " + p.status()
                    + "; only a draft can be changed");
        }
        if (expectedVersion != null && p.version() != expectedVersion) {
            throw ApiException.conflict("stale-version", "Package " + p.code() + " was changed (version " + p.version()
                    + ", expected " + expectedVersion + "); reload and retry");
        }
        return p;
    }

    private PackageView view(Pkg p, boolean details) {
        UUID tenant = TenantContext.current().tenantId();
        String leCode = p.legalEntityId() == null ? null : jdbc.sql(
                        "select code from core.legal_entity where tenant_id = :t and id = :id")
                .param("t", tenant).param("id", p.legalEntityId()).query(String.class).optional().orElse(null);
        List<ChangeView> changes = List.of();
        List<MappingView> mappings = List.of();
        if (details) {
            LocalDate e = p.effectiveDate();
            Map<UUID, String[]> names = new HashMap<>();
            changes = store.changes(p.id()).stream().map(c -> {
                String[] u = unitLabel(names, c.orgUnitId(), e);
                String[] t = unitLabel(names, c.targetOrgUnitId(), e);
                String[] np = unitLabel(names, c.newParentId(), e);
                if ("CREATE".equals(c.changeType())) {
                    t = new String[] {ReorgActivation.text(c.attributes(), "code"), ReorgActivation.text(c.attributes(), "nameVi")};
                    names.put(c.targetOrgUnitId(), t);
                }
                return new ChangeView(c.id(), c.seqNo(), c.changeType(), c.orgUnitId(), u[0], u[1],
                        c.targetOrgUnitId(), t[0], t[1], c.newParentId(), np[0], np[1], c.attributes(), c.status(),
                        c.errorMessage());
            }).toList();
            mappings = store.mappings(p.id()).stream().map(m -> new MappingView(m.id(), m.changeId(), m.mappingType(),
                    m.positionId(), positionCode(m.positionId()), m.employmentId(), m.assignmentKey(), m.employeeNo(),
                    m.employeeName(), m.fromOrgUnitId(), unitLabel(names, m.fromOrgUnitId(), e)[0], m.toOrgUnitId(),
                    unitLabel(names, m.toOrgUnitId(), e)[0], m.toPositionId(), positionCode(m.toPositionId()),
                    m.status(), m.errorMessage())).toList();
        }
        return new PackageView(p.id(), p.code(), p.name(), p.description(), p.effectiveDate(), p.legalEntityId(), leCode,
                p.retro(), p.retroReason(), p.status(), p.workflowInstanceId(), p.impact(), p.payrollLockedThrough(),
                p.submittedAt(), p.decidedAt(), p.activatedAt(), p.mappingCompletedAt(), p.movedCount(),
                p.failedCount(), p.errorMessage(), p.cancelReason(), p.createdAt(), p.createdBy(), p.version(),
                changes, mappings);
    }

    private String[] unitLabel(Map<UUID, String[]> cache, UUID unit, LocalDate e) {
        if (unit == null) {
            return new String[] {null, null};
        }
        return cache.computeIfAbsent(unit, u -> {
            Optional<OrgUnitView> v = orgUnits.findAt(u, e.minusDays(1)).or(() -> orgUnits.findAt(u, e));
            return v.map(x -> new String[] {x.code(), x.nameVi()}).orElseGet(() -> new String[] {unitCode(u), null});
        });
    }

    private String positionCode(UUID id) {
        if (id == null) {
            return null;
        }
        return jdbc.sql("select code from core.position where tenant_id = :t and id = :id")
                .param("t", TenantContext.current().tenantId()).param("id", id).query(String.class).optional()
                .orElse(null);
    }
}
