package vn.yourhrm.core.internal.application;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;
import vn.yourhrm.core.api.CorePermissions;
import vn.yourhrm.core.api.HeadcountProposalLineOutcome;
import vn.yourhrm.core.api.HeadcountProposalResolved;
import vn.yourhrm.core.api.Notifications;
import vn.yourhrm.core.api.Notifications.Audience;
import vn.yourhrm.core.api.Notifications.Recipients;
import vn.yourhrm.core.api.Notifications.SendRequest;
import vn.yourhrm.core.internal.application.PositionService.Attributes;
import vn.yourhrm.core.internal.application.PositionService.PositionView;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Headcount change proposals (C-25, BR-CORE-022/024; decision CORE-P2-08 / D-core-06): an approved staffing plan
 * ({@code rec.StaffingPlanApproved}) never writes the position FTE budgets itself. Core records a proposal per plan
 * version with one line per plan line: the planned FTE is <b>absolute</b>, so applying a line <b>overwrites</b> the
 * position's {@code fte_budget} as an effective-dated change from the plan period start (no increments; replaying the
 * event changes nothing: one proposal per plan version). An admin reviews it, then applies it (all or chosen lines)
 * or dismisses it with a reason. A newer approved version of the same plan supersedes a still-pending proposal.
 *
 * <p>Lines of proposed positions (no Core position yet) are shown as NO_POSITION: the admin creates the position
 * first; a later plan version then carries its id. Applying is all-or-nothing and uses the admin's own
 * {@code core.position.update} rights on each position. The "Create position" action of the screen opens the
 * position form prefilled from such a line (CORE-P2-32): Core never creates positions by itself.
 *
 * <p>Applying or dismissing publishes {@code core.HeadcountProposalResolved} through the outbox with the outcome of
 * every line, for Recruitment (CORE-P2-33).
 */
@Service
public class HeadcountProposalService {

    private static final Logger log = LoggerFactory.getLogger(HeadcountProposalService.class);
    static final String SOURCE = "REC_STAFFING_PLAN";

    private final JdbcClient jdbc;
    private final PositionService positions;
    private final AuthorizationService authz;
    private final ObjectProvider<Notifications> notifications;
    private final AuditLog audit;
    private final BusinessClock clock;
    private final ApplicationEventPublisher events;

    public HeadcountProposalService(JdbcClient jdbc, PositionService positions, AuthorizationService authz,
            ObjectProvider<Notifications> notifications, AuditLog audit, BusinessClock clock,
            ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.positions = positions;
        this.authz = authz;
        this.notifications = notifications;
        this.audit = audit;
        this.clock = clock;
        this.events = events;
    }

    /** {@code rec.StaffingPlanApproved} as Core reads it (its own DTO: Core does not depend on Recruitment). */
    public record PlanApproved(UUID eventId, UUID planId, UUID legalEntityId, String planCode, int planVersion,
            UUID supersededPlanId, LocalDate periodStart, LocalDate periodEnd, List<PlanLine> lines) {

        public PlanApproved {
            Objects.requireNonNull(planId, "planId");
            Objects.requireNonNull(legalEntityId, "legalEntityId");
            Objects.requireNonNull(periodStart, "periodStart");
            lines = lines == null ? List.of() : List.copyOf(lines);
        }
    }

    public record PlanLine(UUID lineId, UUID orgUnitId, UUID positionId, String proposedPositionRef, UUID jobTitleId,
            UUID gradeId, int plannedHc, BigDecimal plannedFte) {
    }

    public record ProposalView(UUID id, UUID planId, String planCode, int planVersion, UUID supersededPlanId,
            UUID legalEntityId, String legalEntityCode, LocalDate effectiveDate, LocalDate periodEnd, String status,
            Instant createdAt, Instant decidedAt, UUID decidedBy, String decidedByName, String decisionNote,
            int lineCount, int changeCount, int version, List<LineView> lines) {
    }

    public record LineView(UUID id, UUID planLineId, UUID orgUnitId, String orgUnitName, UUID positionId,
            String positionCode, String positionTitle, String proposedPositionRef, int plannedHc,
            BigDecimal plannedFte, BigDecimal currentFte, String status, Instant appliedAt, String errorMessage,
            UUID jobTitleId, UUID gradeId) {
    }

    // ------------------------------------------------------------------------------------------------ intake

    /**
     * Records the proposal of an approved plan version (bus consumer, tenant bound, no user). Idempotent: a second
     * delivery of the same plan version returns {@code false} and changes nothing.
     */
    @Transactional
    public boolean receive(PlanApproved e) {
        UUID tenant = TenantContext.current().tenantId();
        UUID id = Ids.newId();
        int inserted = jdbc.sql("""
                        insert into core.headcount_proposal (tenant_id, id, source, source_event_id, plan_id, plan_code,
                               plan_version, superseded_plan_id, legal_entity_id, effective_date, period_end)
                        values (:t, :id, :src, :ev, :plan, :code, :ver, :sup, :le, :eff, :end)
                        on conflict (tenant_id, source, plan_id) do nothing""")
                .param("t", tenant).param("id", id).param("src", SOURCE).param("ev", e.eventId())
                .param("plan", e.planId()).param("code", e.planCode() == null ? e.planId().toString() : e.planCode())
                .param("ver", e.planVersion()).param("sup", e.supersededPlanId()).param("le", e.legalEntityId())
                .param("eff", e.periodStart()).param("end", e.periodEnd())
                .update();
        if (inserted == 0) {
            return false;
        }
        int changes = 0;
        for (PlanLine l : e.lines()) {
            if (l.lineId() == null || l.plannedFte() == null) {
                continue;
            }
            String status = "NO_POSITION";
            String error = null;
            BigDecimal current = null;
            UUID position = l.positionId();
            if (position != null) {
                Optional<PositionView> v = positions.findAt(position, e.periodStart());
                if (v.isEmpty()) {
                    error = "Position " + position + " is not in effect on " + e.periodStart();
                    position = positionExists(tenant, position) ? position : null;
                } else {
                    current = v.get().fteBudget();
                    boolean same = current != null && current.compareTo(l.plannedFte()) == 0;
                    status = same ? "UNCHANGED" : "PENDING";
                    changes += same ? 0 : 1;
                }
            }
            jdbc.sql("""
                            insert into core.headcount_proposal_line (tenant_id, id, proposal_id, plan_line_id, org_unit_id,
                                   position_id, proposed_position_ref, job_title_id, grade_id, planned_hc, planned_fte,
                                   current_fte, status, error_message)
                            values (:t, :id, :p, :line, :ou, :pos, :ref, :jt, :g, :hc, :fte, :cur, :s, :err)
                            on conflict (tenant_id, proposal_id, plan_line_id) do nothing""")
                    .param("t", tenant).param("id", Ids.newId()).param("p", id).param("line", l.lineId())
                    .param("ou", l.orgUnitId()).param("pos", position).param("ref", l.proposedPositionRef())
                    .param("jt", l.jobTitleId()).param("g", l.gradeId()).param("hc", l.plannedHc())
                    .param("fte", l.plannedFte()).param("cur", current).param("s", status).param("err", error)
                    .update();
        }
        if (e.supersededPlanId() != null) {
            jdbc.sql("""
                            update core.headcount_proposal set status = 'SUPERSEDED', version = version + 1
                             where tenant_id = :t and source = :src and plan_id = :sup and status = 'PENDING'""")
                    .param("t", tenant).param("src", SOURCE).param("sup", e.supersededPlanId()).update();
        }
        audit.record(new BusinessAction("HEADCOUNT_PROPOSAL_RECEIVED", "core", "headcount_proposal", id,
                e.legalEntityId(), Map.of("planCode", String.valueOf(e.planCode()),
                        "planVersion", String.valueOf(e.planVersion()), "changes", String.valueOf(changes))));
        notifyReceived(id, e, changes);
        return true;
    }

    private boolean positionExists(UUID tenant, UUID position) {
        return jdbc.sql("select exists (select 1 from core.position where tenant_id = :t and id = :id)")
                .param("t", tenant).param("id", position).query(Boolean.class).single();
    }

    private void notifyReceived(UUID id, PlanApproved e, int changes) {
        Notifications n = notifications.getIfAvailable();
        if (n == null || changes == 0) {
            return;
        }
        try {
            n.send(new SendRequest(PositionCatalogues.HEADCOUNT_PROPOSAL_RECEIVED, "core",
                    new Recipients(Set.of(), List.of(Audience.permission(CorePermissions.POSITION_UPDATE,
                            new AuthorizationTarget.LegalEntity(e.legalEntityId())))),
                    Map.of("planCode", String.valueOf(e.planCode()), "planVersion", e.planVersion(),
                            "effectiveDate", e.periodStart().toString(), "lineCount", changes),
                    "core.headcount_proposal", id, "/core/positions/headcount-proposals/" + id,
                    "headcount-proposal:" + id, null));
        } catch (RuntimeException ex) {
            log.warn("Headcount proposal {} notification not sent", id, ex);
        }
    }

    // ------------------------------------------------------------------------------------------------ reads

    /** Proposals of the legal entities the caller may view positions of (newest first). */
    @Transactional(readOnly = true)
    public List<ProposalView> list(String status) {
        LocalDate today = clock.today();
        return jdbc.sql("""
                        select id, legal_entity_id from core.headcount_proposal
                         where tenant_id = :t and (cast(:s as text) is null or status = :s)
                         order by created_at desc, id desc limit 500""")
                .param("t", TenantContext.current().tenantId()).param("s", status)
                .query((rs, n) -> new UUID[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)}).list()
                .stream()
                .filter(r -> authz.can(CorePermissions.POSITION_VIEW, new AuthorizationTarget.LegalEntity(r[1]), today))
                .map(r -> view(r[0], false)).toList();
    }

    /** One proposal with its lines (404 outside the caller's scope). */
    @Transactional(readOnly = true)
    public ProposalView get(UUID id) {
        ProposalView v = view(id, true);
        if (!authz.can(CorePermissions.POSITION_VIEW, new AuthorizationTarget.LegalEntity(v.legalEntityId()),
                clock.today())) {
            throw ApiException.notFound("Headcount proposal", id);
        }
        return v;
    }

    private ProposalView view(UUID id, boolean withLines) {
        UUID tenant = TenantContext.current().tenantId();
        ProposalView head = jdbc.sql("""
                        select p.id, p.plan_id, p.plan_code, p.plan_version, p.superseded_plan_id, p.legal_entity_id,
                               le.code, p.effective_date, p.period_end, p.status, p.created_at, p.decided_at,
                               p.decided_by, coalesce(u.display_name, u.login), p.decision_note,
                               (select count(*) from core.headcount_proposal_line l
                                 where l.tenant_id = p.tenant_id and l.proposal_id = p.id),
                               (select count(*) from core.headcount_proposal_line l
                                 where l.tenant_id = p.tenant_id and l.proposal_id = p.id
                                   and l.status in ('PENDING','APPLIED','FAILED')),
                               p.version
                          from core.headcount_proposal p
                          left join core.legal_entity le on le.tenant_id = p.tenant_id and le.id = p.legal_entity_id
                          left join core.user_account u on u.tenant_id = p.tenant_id and u.id = p.decided_by
                         where p.tenant_id = :t and p.id = :id""")
                .param("t", tenant).param("id", id)
                .query((rs, n) -> new ProposalView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getString(3), rs.getInt(4), rs.getObject(5, UUID.class), rs.getObject(6, UUID.class),
                        rs.getString(7), rs.getObject(8, LocalDate.class), rs.getObject(9, LocalDate.class),
                        rs.getString(10), rs.getTimestamp(11).toInstant(),
                        rs.getTimestamp(12) == null ? null : rs.getTimestamp(12).toInstant(),
                        rs.getObject(13, UUID.class), rs.getString(14), rs.getString(15), rs.getInt(16),
                        rs.getInt(17), rs.getInt(18), List.of()))
                .optional().orElseThrow(() -> ApiException.notFound("Headcount proposal", id));
        if (!withLines) {
            return head;
        }
        List<LineView> lines = jdbc.sql("""
                        select l.id, l.plan_line_id, l.org_unit_id, ouv.name_vi, l.position_id, pos.code,
                               coalesce(pv.title_override, jt.name_vi), l.proposed_position_ref, l.planned_hc,
                               l.planned_fte, l.current_fte, l.status, l.applied_at, l.error_message,
                               l.job_title_id, l.grade_id
                          from core.headcount_proposal_line l
                          left join core.org_unit_version ouv on ouv.tenant_id = l.tenant_id and ouv.org_unit_id = l.org_unit_id
                                and ouv.valid_during @> cast(:d as date)
                          left join core.position pos on pos.tenant_id = l.tenant_id and pos.id = l.position_id
                          left join core.position_version pv on pv.tenant_id = l.tenant_id and pv.position_id = l.position_id
                                and pv.valid_during @> cast(:d as date)
                          left join core.job_title jt on jt.tenant_id = l.tenant_id and jt.id = coalesce(pv.job_title_id, l.job_title_id)
                         where l.tenant_id = :t and l.proposal_id = :p
                         order by ouv.name_vi nulls last, pos.code nulls last, l.proposed_position_ref, l.id""")
                .param("t", tenant).param("p", id).param("d", head.effectiveDate())
                .query((rs, n) -> new LineView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getString(4), rs.getObject(5, UUID.class), rs.getString(6),
                        rs.getString(7), rs.getString(8), rs.getInt(9), rs.getBigDecimal(10), rs.getBigDecimal(11),
                        rs.getString(12), rs.getTimestamp(13) == null ? null : rs.getTimestamp(13).toInstant(),
                        rs.getString(14), rs.getObject(15, UUID.class), rs.getObject(16, UUID.class)))
                .list();
        return new ProposalView(head.id(), head.planId(), head.planCode(), head.planVersion(), head.supersededPlanId(),
                head.legalEntityId(), head.legalEntityCode(), head.effectiveDate(), head.periodEnd(), head.status(),
                head.createdAt(), head.decidedAt(), head.decidedBy(), head.decidedByName(), head.decisionNote(),
                head.lineCount(), head.changeCount(), head.version(), lines);
    }

    // ------------------------------------------------------------------------------------------------ decisions

    /**
     * Applies the proposal: every PENDING line (or only {@code lineIds}) overwrites its position's FTE budget from
     * the effective date; the other PENDING lines are dismissed. All or nothing: one refused line (no right on the
     * position, position changed meanwhile, ...) refuses the whole application.
     */
    @Transactional
    public ProposalView apply(UUID id, List<UUID> lineIds, String note, int expectedVersion) {
        UUID tenant = TenantContext.current().tenantId();
        ProposalView p = lockPending(id, expectedVersion, CorePermissions.POSITION_UPDATE);
        Set<UUID> chosen = lineIds == null || lineIds.isEmpty() ? null : new HashSet<>(lineIds);
        List<LineView> pending = p.lines().stream().filter(l -> "PENDING".equals(l.status())).toList();
        if (chosen != null) {
            Set<UUID> known = new HashSet<>(pending.stream().map(LineView::id).toList());
            if (!known.containsAll(chosen)) {
                throw ApiException.unprocessable("line-not-pending", "Only pending lines of the proposal can be applied");
            }
        }
        List<LineView> toApply = pending.stream().filter(l -> chosen == null || chosen.contains(l.id())).toList();
        if (toApply.isEmpty()) {
            throw ApiException.unprocessable("nothing-to-apply", "The proposal has no pending line to apply");
        }
        UUID actor = TenantContext.current().userAccountId();
        for (LineView l : toApply) {
            PositionView before = positions.get(l.positionId(), p.effectiveDate()); // scope check (404 outside)
            Attributes a = before.attributes();
            Attributes changed = new Attributes(a.titleOverride(), a.jobTitleId(), a.orgUnitId(), a.locationId(),
                    a.costCentreId(), a.reportsToPositionId(), a.gradeMinId(), a.gradeMaxId(), l.plannedFte(),
                    a.status(), a.critical());
            positions.changeFrom(l.positionId(), p.effectiveDate(), changed, null);
            jdbc.sql("""
                            update core.headcount_proposal_line set status = 'APPLIED', applied_at = now(),
                                   error_message = null
                             where tenant_id = :t and id = :id""")
                    .param("t", tenant).param("id", l.id()).update();
        }
        jdbc.sql("""
                        update core.headcount_proposal_line set status = 'DISMISSED'
                         where tenant_id = :t and proposal_id = :p and status = 'PENDING'""")
                .param("t", tenant).param("p", id).update();
        decide(id, "APPLIED", note, actor);
        audit.record(new BusinessAction("HEADCOUNT_PROPOSAL_APPLY", "core", "headcount_proposal", id,
                p.legalEntityId(), Map.of("planCode", p.planCode(), "planVersion", String.valueOf(p.planVersion()),
                        "applied", String.valueOf(toApply.size()), "effectiveDate", p.effectiveDate().toString())));
        return resolved(id);
    }

    /** Dismisses the whole proposal with a reason; no FTE budget changes. */
    @Transactional
    public ProposalView dismiss(UUID id, String reason, int expectedVersion) {
        if (reason == null || reason.isBlank()) {
            throw ApiException.unprocessable("reason-required", "A reason is required to dismiss a proposal");
        }
        UUID tenant = TenantContext.current().tenantId();
        ProposalView p = lockPending(id, expectedVersion, CorePermissions.POSITION_UPDATE);
        jdbc.sql("""
                        update core.headcount_proposal_line set status = 'DISMISSED'
                         where tenant_id = :t and proposal_id = :p and status = 'PENDING'""")
                .param("t", tenant).param("p", id).update();
        decide(id, "DISMISSED", reason.strip(), TenantContext.current().userAccountId());
        audit.record(new BusinessAction("HEADCOUNT_PROPOSAL_DISMISS", "core", "headcount_proposal", id,
                p.legalEntityId(), Map.of("planCode", p.planCode(), "planVersion", String.valueOf(p.planVersion()))));
        return resolved(id);
    }

    /** Publishes {@code core.HeadcountProposalResolved} (outboxed in this transaction) and returns the proposal. */
    private ProposalView resolved(UUID id) {
        ProposalView v = view(id, true);
        events.publishEvent(new HeadcountProposalResolved(TenantContext.current().tenantId(), v.id(), v.planId(),
                v.planCode(), v.planVersion(), v.legalEntityId(), v.effectiveDate(), v.status(), v.decisionNote(),
                v.lines().stream().map(l -> new HeadcountProposalLineOutcome(l.planLineId(), l.positionId(),
                        l.positionId() == null ? l.proposedPositionRef() : null, outcome(l.status()),
                        l.plannedFte())).toList()));
        return v;
    }

    /** Line status after the decision to the published outcome: DISMISSED and FAILED lines were not applied. */
    static String outcome(String lineStatus) {
        return switch (lineStatus) {
            case "APPLIED" -> HeadcountProposalLineOutcome.APPLIED;
            case "UNCHANGED" -> HeadcountProposalLineOutcome.UNCHANGED;
            case "NO_POSITION" -> HeadcountProposalLineOutcome.NO_POSITION;
            default -> HeadcountProposalLineOutcome.SKIPPED;
        };
    }

    private ProposalView lockPending(UUID id, int expectedVersion, String permission) {
        UUID tenant = TenantContext.current().tenantId();
        jdbc.sql("select 1 from core.headcount_proposal where tenant_id = :t and id = :id for update")
                .param("t", tenant).param("id", id).query((rs, n) -> 1).optional()
                .orElseThrow(() -> ApiException.notFound("Headcount proposal", id));
        ProposalView p = view(id, true);
        if (!authz.can(permission, new AuthorizationTarget.LegalEntity(p.legalEntityId()), clock.today())) {
            throw ApiException.notFound("Headcount proposal", id);
        }
        if (!"PENDING".equals(p.status())) {
            throw ApiException.conflict("proposal-not-pending", "The proposal is already " + p.status());
        }
        if (p.version() != expectedVersion) {
            throw ApiException.conflict("stale-version", "The proposal changed; reload it");
        }
        return p;
    }

    private void decide(UUID id, String status, String note, UUID actor) {
        jdbc.sql("""
                        update core.headcount_proposal set status = :s, decided_at = now(), decided_by = :a,
                               decision_note = :n, updated_by = :a, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("s", status).param("a", actor).param("n", note == null || note.isBlank() ? null : note.strip())
                .param("t", TenantContext.current().tenantId()).param("id", id).update();
    }
}
