package vn.yourhrm.people.internal.application.appraisal;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;
import vn.yourhrm.core.api.JobCatalogue;
import vn.yourhrm.core.api.Notifications;
import vn.yourhrm.core.api.Notifications.Audience;
import vn.yourhrm.core.api.Notifications.Recipients;
import vn.yourhrm.core.api.Notifications.SendRequest;
import vn.yourhrm.core.api.OrgStructure;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.ApprovalSubjects;
import vn.yourhrm.people.internal.application.EmployeeAccess;
import vn.yourhrm.people.internal.application.appraisal.AppraisalConfigService.TemplateView;
import vn.yourhrm.people.internal.application.appraisal.AppraisalCycleService.GoalInput;
import vn.yourhrm.people.internal.application.appraisal.AppraisalRecords.AppraisalView;
import vn.yourhrm.people.internal.application.appraisal.AppraisalRecords.CheckinView;
import vn.yourhrm.people.internal.application.appraisal.AppraisalRecords.CycleView;
import vn.yourhrm.people.internal.application.appraisal.AppraisalRecords.GoalView;
import vn.yourhrm.people.internal.application.appraisal.AppraisalRecords.ReviewView;
import vn.yourhrm.people.internal.application.contract.ContractRecords;
import vn.yourhrm.people.internal.application.contract.ContractRecords.ContractView;
import vn.yourhrm.people.internal.application.contract.ContractTerms;
import vn.yourhrm.people.internal.application.contract.ProbationService;
import vn.yourhrm.people.internal.application.family.SelfServiceScope;
import vn.yourhrm.people.internal.domain.appraisal.AppraisalForm;
import vn.yourhrm.people.internal.domain.appraisal.AppraisalForm.WeightedGoal;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.HrJson;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.time.BusinessClock;
import vn.yourhrm.shared.workflow.api.WorkflowService;
import vn.yourhrm.shared.workflow.api.WorkflowService.StartRequest;

/**
 * One appraisal (BR-PPL-091/092/094, process P6), acted on by three parties:
 * <ul>
 *   <li>the employee (ESS, {@code hr.ess.request} SELF): proposes goals for the manager's approval
 *       ({@code hr.APPRAISAL_GOALS}), records progress check-ins, writes the self review, acknowledges the final
 *       result; peers write the peer reviews they were asked for;</li>
 *   <li>the line manager ({@code hr.appraisal.review}, usually DIRECT_REPORTS): sets goals (approved at once), writes
 *       the manager review (the score proposes the rating), asks peers for a 360 review;</li>
 *   <li>HR ({@code hr.appraisal.update}): cancels an appraisal, starts and finalises probation appraisals and turns the
 *       recommendation into the probation result of BR-PPL-052.</li>
 * </ul>
 * A FINALISED appraisal is locked (BR-PPL-092); only the employee's acknowledgement is recorded afterwards.
 */
@Service
public class AppraisalService {

    /** Who acts on an appraisal. */
    public enum Actor {
        SELF, MANAGER, HR
    }

    public record Detail(AppraisalView appraisal, CycleView cycle, TemplateView template, List<GoalView> goals,
            List<CheckinView> checkins, List<ReviewView> reviews) {
    }

    public record CheckinInput(LocalDate checkinDate, BigDecimal actualValue, BigDecimal progressPct,
            String comment) {
    }

    public record ReviewInput(Map<String, BigDecimal> goalScores, Map<String, BigDecimal> competencyScores,
            String recommendation, String comment, Integer version) {
    }

    public record ProbationStart(UUID templateId, UUID reviewerEmploymentId) {
    }

    public record ProbationResultInput(LocalDate resultDate, String signatoryName, String signatoryTitle,
            ContractTerms nextContract, LocalDate endsOn, Integer version, String lateReason) {
    }

    public record ProbationApplied(AppraisalView appraisal, ProbationService.Recorded result) {
    }

    private final HrDb db;
    private final HrJson json;
    private final AppraisalRecords records;
    private final AppraisalConfigService config;
    private final AppraisalCycleService cycles;
    private final EmployeeAccess access;
    private final SelfServiceScope self;
    private final AuthorizationService authz;
    private final WorkflowService workflow;
    private final ContractRecords contracts;
    private final ProbationService probation;
    private final BusinessClock clock;
    private final AppraisalAccess appraisalAccess;
    private final ObjectProvider<OrgStructure> orgStructure;
    private final AuditLog audit;
    private final ObjectProvider<JobCatalogue> jobs;
    private final Notifications notifications;

    public AppraisalService(HrDb db, HrJson json, AppraisalRecords records, AppraisalConfigService config,
            AppraisalCycleService cycles, EmployeeAccess access, SelfServiceScope self, AuthorizationService authz,
            WorkflowService workflow, ContractRecords contracts, ProbationService probation, BusinessClock clock,
            AppraisalAccess appraisalAccess, ObjectProvider<OrgStructure> orgStructure, AuditLog audit,
            Notifications notifications, ObjectProvider<JobCatalogue> jobs) {
        this.jobs = jobs;
        this.audit = audit;
        this.notifications = notifications;
        this.appraisalAccess = appraisalAccess;
        this.orgStructure = orgStructure;
        this.db = db;
        this.json = json;
        this.records = records;
        this.config = config;
        this.cycles = cycles;
        this.access = access;
        this.self = self;
        this.authz = authz;
        this.workflow = workflow;
        this.contracts = contracts;
        this.probation = probation;
        this.clock = clock;
    }

    // ================================================================================================ reads

    /**
     * HR / manager view (PPL-P2C-05): any of {@code hr.appraisal.view / update / review / calibrate} on the employee
     * (403 none held, 404 out of scope). A manager never opens their own appraisal here ({@code own-appraisal}) unless
     * an HR permission other than {@code review} reaches it.
     */
    @HrTransactional(readOnly = true)
    public Detail detail(UUID id) {
        appraisalAccess.requireAnyHeld();
        AppraisalView a = records.appraisal(id);
        LocalDate today = clock.today();
        if (!appraisalAccess.canRead(a.employmentId(), today)) {
            throw ApiException.notFound("Appraisal", id);
        }
        if (ownEmployments().contains(a.employmentId()) && !appraisalAccess.canAny(List.of(
                PeoplePermissions.APPRAISAL_VIEW, PeoplePermissions.APPRAISAL_UPDATE,
                PeoplePermissions.APPRAISAL_CALIBRATE), a.employmentId(), today)) {
            throw ApiException.unprocessable("own-appraisal", "Open your own appraisal in self-service");
        }
        return detail(a, records.reviews(id));
    }

    /**
     * The employee's view of an own appraisal: the manager review and the proposed rating only once finalised, peer
     * reviews never (anonymous 360).
     */
    @HrTransactional(readOnly = true)
    public Detail myDetail(UUID id) {
        AppraisalView a = requireOwn(id);
        boolean finalised = "FINALISED".equals(a.status());
        List<ReviewView> reviews = records.reviews(id).stream()
                .filter(r -> "SELF".equals(r.reviewerType()) || ("MANAGER".equals(r.reviewerType()) && finalised))
                .toList();
        if (!"FINALISED".equals(a.status())) {
            a = new AppraisalView(a.id(), a.employmentId(), a.personId(), a.legalEntityId(), a.employeeNo(),
                    a.employeeName(), a.appraisalType(), a.cycleId(), a.cycleCode(), a.templateId(), a.contractId(),
                    a.periodStart(), a.periodEnd(), a.status(), a.goalsStatus(), a.reviewerEmploymentId(),
                    a.selfScore(), null, null, null, null, null, null, null, null, null, a.employeeComment(), null,
                    a.version(), a.goalsReopenReason(), null, 0, 0);
        }
        return detail(a.withoutPeers(), reviews);
    }

    private Detail detail(AppraisalView a, List<ReviewView> reviews) {
        CycleView c = a.cycleId() == null ? null : records.cycle(a.cycleId());
        return new Detail(a, c, config.template(a.templateId()), records.goalsOfAppraisal(a.id()),
                records.checkins(a.id()), reviews);
    }

    /** An active KPI as the employee sees it when proposing goals (PPL-P2C-05). */
    public record EssKpi(UUID id, String code, String name, String description, String unit, String category) {
    }

    /** The active KPIs of the library, for the employee's goal proposal ({@code hr.ess.request}, PPL-P2C-05). */
    @HrTransactional(readOnly = true)
    public List<EssKpi> essKpis() {
        self.require(PeoplePermissions.ESS_REQUEST);
        return config.kpis(true).stream().map(k -> new EssKpi(k.id(), k.code(), k.name(), k.description(), k.unit(),
                k.category())).toList();
    }

    /**
     * The company goals of the cycle of an own appraisal and the org-unit goals of the employee's unit and its parent
     * units, to cascade a proposed goal from ({@code parentGoalId}; PPL-P2C-05).
     */
    @HrTransactional(readOnly = true)
    public List<GoalView> myCycleGoals(UUID id) {
        AppraisalView a = requireOwn(id);
        if (a.cycleId() == null) {
            return List.of();
        }
        LocalDate today = clock.today();
        UUID unit = org(a.employmentId())[0];
        Set<UUID> units = new HashSet<>();
        if (unit != null) {
            units.add(unit);
            OrgStructure tree = orgStructure.getIfAvailable();
            if (tree != null) {
                tree.ancestors(unit, today).forEach(u -> units.add(u.id()));
            }
        }
        return records.cycleGoals(a.cycleId()).stream()
                .filter(g -> "COMPANY".equals(g.goalLevel())
                        || ("ORG_UNIT".equals(g.goalLevel()) && g.orgUnitId() != null && units.contains(g.orgUnitId())))
                .toList();
    }

    /** The current user's own appraisals, newest first. */
    @HrTransactional(readOnly = true)
    public List<AppraisalView> mine() {
        List<UUID> employments = self.require(PeoplePermissions.ESS_VIEW).employmentIds();
        return db.jdbc().sql(AppraisalRecords.APPRAISAL_SELECT + " " + """
                         where a.tenant_id = :t and a.employment_id in (:e) and a.status <> 'CANCELLED'
                         order by a.period_end desc, a.created_at desc""")
                .param("t", tenant()).param("e", employments)
                .query((rs, n) -> AppraisalRecords.appraisal(rs).withoutPeers()).list();
    }

    /** Open appraisals the user reviews as manager ({@code hr.appraisal.review} scope), e.g. the team page. */
    @HrTransactional(readOnly = true)
    public List<AppraisalView> team(boolean includeClosed) {
        LocalDate today = clock.today();
        var scope = access.scope(PeoplePermissions.APPRAISAL_REVIEW, today, "s");
        Set<UUID> own = ownEmployments();
        return db.jdbc().sql(AppraisalRecords.APPRAISAL_SELECT + " " + """
                          left join lateral (select x.org_unit_id, x.location_id from hr.assignment x
                                where x.tenant_id = e.tenant_id and x.employment_id = e.id
                                  and x.assignment_type = 'PRIMARY' and x.superseded_at is null
                                order by (x.valid_during @> cast(:asOf as date)) desc, x.valid_from desc limit 1) pa on true
                         where a.tenant_id = :t and (:all or a.status not in ('FINALISED','CANCELLED'))
                           and""" + " " + scope.sql() + " order by a.period_end desc, e.employee_no")
                .param("t", tenant()).param("asOf", today).param("all", includeClosed).params(scope.params())
                .query((rs, n) -> AppraisalRecords.appraisal(rs)).list().stream()
                .filter(a -> !own.contains(a.employmentId())).toList();
    }

    /** Peer reviews the current user was asked to write. */
    @HrTransactional(readOnly = true)
    public List<Map<String, Object>> myPeerReviews() {
        List<UUID> employments = self.require(PeoplePermissions.ESS_VIEW).employmentIds();
        return db.jdbc().sql("""
                        select r.id as review_id, r.status, r.version, a.id as appraisal_id, a.cycle_code,
                               a.period_end, p.full_name as employee_name, e.employee_no
                          from hr.appraisal_review r
                          join hr.appraisal a on a.tenant_id = r.tenant_id and a.id = r.appraisal_id
                          join hr.employment e on e.tenant_id = a.tenant_id and e.id = a.employment_id
                          join hr.person p on p.tenant_id = e.tenant_id and p.id = e.person_id
                         where r.tenant_id = :t and r.reviewer_type = 'PEER' and r.reviewer_employment_id in (:e)
                           and a.status not in ('FINALISED','CANCELLED')
                         order by a.period_end desc""")
                .param("t", tenant()).param("e", employments).query((rs, n) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("reviewId", rs.getObject("review_id", UUID.class));
                    m.put("appraisalId", rs.getObject("appraisal_id", UUID.class));
                    m.put("cycleCode", rs.getString("cycle_code"));
                    m.put("periodEnd", rs.getObject("period_end", LocalDate.class));
                    m.put("employeeName", rs.getString("employee_name"));
                    m.put("employeeNo", rs.getString("employee_no"));
                    m.put("status", rs.getString("status"));
                    m.put("version", rs.getInt("version"));
                    return m;
                }).list();
    }

    // ================================================================================================ goals

    /**
     * Replaces the individual goals of an appraisal while they are open (goals DRAFT / RETURNED; appraisal not yet
     * in review). A goal may cascade from a company / org-unit goal of the cycle; a key result belongs to an
     * objective of the same appraisal (given by its index in the list, {@code parentIndex}).
     */
    @HrTransactional
    public List<GoalView> saveGoals(UUID id, Actor actor, List<GoalItem> goals, Integer version) {
        AppraisalView a = require(id, actor);
        AppraisalCycleService.checkVersion(a.version(), version);
        if (a.closed() || !List.of("DRAFT", "RETURNED").contains(a.goalsStatus())
                || (!a.probation() && !"DRAFT".equals(a.status()))) {
            throw ApiException.conflict("goals-locked", "The goals can no longer change (status " + a.status()
                    + ", goals " + a.goalsStatus() + ")");
        }
        List<GoalItem> items = goals == null ? List.of() : goals;
        // PPL-P2C-08: a goal with progress check-ins (or an objective whose key results have some) is never edited in
        // place nor deleted: sent back unchanged (same id) it stays, otherwise it is SUPERSEDED (kept, not scored)
        List<GoalView> current = records.activeGoalsOfAppraisal(id);
        Set<UUID> withCheckins = new HashSet<>(db.jdbc().sql("""
                        select g.id from hr.kpi_goal g
                         where g.tenant_id = :t and g.appraisal_id = :a and g.status = 'ACTIVE'
                           and (exists (select 1 from hr.kpi_goal_checkin c where c.tenant_id = g.tenant_id
                                         and c.goal_id = g.id)
                                or exists (select 1 from hr.kpi_goal k where k.tenant_id = g.tenant_id
                                            and k.parent_goal_id = g.id and k.status = 'SUPERSEDED'))""")
                .param("t", tenant()).param("a", id).query(UUID.class).list());
        Map<UUID, GoalView> locked = new LinkedHashMap<>();
        for (GoalView g : current) {
            if (withCheckins.contains(g.id())) {
                locked.put(g.id(), g);
            }
        }
        for (GoalView g : current) {
            if (withCheckins.contains(g.id()) && "KEY_RESULT".equals(g.goalKind()) && g.parentGoalId() != null) {
                current.stream().filter(o -> o.id().equals(g.parentGoalId())).findFirst()
                        .ifPresent(o -> locked.put(o.id(), o));
            }
        }
        db.jdbc().sql("""
                        delete from hr.kpi_goal g where g.tenant_id = :t and g.appraisal_id = :a and g.status = 'ACTIVE'
                           and not (g.id = any(cast(:keep as uuid[])))""")
                .param("t", tenant()).param("a", id).param("keep", locked.keySet().toArray(UUID[]::new)).update();
        Set<UUID> kept = new HashSet<>();
        List<UUID> ids = new ArrayList<>();
        int i = 0;
        for (GoalItem g : items) {
            String kind = AppraisalCycleService.kind(g.goalKind());
            UUID parent = g.parentGoalId();
            if ("KEY_RESULT".equals(kind)) {
                if (g.parentIndex() == null || g.parentIndex() < 0 || g.parentIndex() >= ids.size()
                        || !"OBJECTIVE".equals(AppraisalCycleService.kind(items.get(g.parentIndex()).goalKind()))) {
                    throw ApiException.unprocessable("invalid-parent-goal",
                            "A key result names an objective listed before it (parentIndex)");
                }
                parent = ids.get(g.parentIndex());
            } else if (parent != null) {
                GoalView p = records.goal(parent);
                if (p.appraisalId() != null || a.cycleId() == null || !a.cycleId().equals(p.cycleId())) {
                    throw ApiException.unprocessable("invalid-parent-goal",
                            "A goal cascades from a company / org-unit goal of the same cycle");
                }
            }
            BigDecimal weight = "KEY_RESULT".equals(kind) ? null : g.weight();
            int order = g.sortOrder() == null ? i : g.sortOrder();
            GoalView old = g.id() == null ? null : locked.get(g.id());
            if (old != null && !kept.contains(old.id()) && unchanged(old, g, kind, parent, weight)) {
                kept.add(old.id());
                ids.add(old.id());
                db.jdbc().sql("update hr.kpi_goal set sort_order = :o where tenant_id = :t and id = :id")
                        .param("o", order).param("t", tenant()).param("id", old.id()).update();
            } else {
                ids.add(cycles.insertGoal(a.cycleId(), id, "INDIVIDUAL", null, new GoalInput("INDIVIDUAL", null,
                        parent, g.kpiId(), kind, g.title(), g.description(), g.unit(), g.targetValue(), weight, order),
                        kind));
            }
            i++;
        }
        String why = a.goalsReopenReason() == null ? "Mục tiêu được điều chỉnh" : a.goalsReopenReason();
        for (GoalView old : locked.values()) {
            if (kept.contains(old.id())) {
                continue;
            }
            db.jdbc().sql("""
                            update hr.kpi_goal set status = 'SUPERSEDED', superseded_at = now(), superseded_by = :actor,
                                   superseded_reason = :r, updated_by = :actor, version = version + 1
                             where tenant_id = :t and id = :id""")
                    .param("actor", actor()).param("r", why).param("t", tenant()).param("id", old.id()).update();
            audit.record(new BusinessAction("APPRAISAL_GOAL_SUPERSEDED", "hr", AppraisalCatalogues.SUBJECT_TYPE, id,
                    a.legalEntityId(), Map.of("goalId", old.id().toString(), "goalTitle", old.title(), "reason", why)));
        }
        touch(id);
        return records.activeGoalsOfAppraisal(id);
    }

    /**
     * A goal row of {@link #saveGoals}; {@code parentIndex}: the objective of a key result, by position; {@code id}:
     * the goal it was loaded from (a goal with check-ins sent back unchanged is kept, PPL-P2C-08).
     */
    public record GoalItem(String goalKind, String title, String description, UUID kpiId, String unit,
            BigDecimal targetValue, BigDecimal weight, UUID parentGoalId, Integer parentIndex, Integer sortOrder,
            UUID id) {
    }

    private static boolean unchanged(GoalView old, GoalItem g, String kind, UUID parent, BigDecimal weight) {
        return kind.equals(old.goalKind())
                && Objects.equals(AppraisalConfigService.trim(g.title()), old.title())
                && Objects.equals(AppraisalConfigService.trim(g.description()), old.description())
                && Objects.equals(AppraisalConfigService.trim(g.unit()), old.unit())
                && Objects.equals(g.kpiId(), old.kpiId()) && Objects.equals(parent, old.parentGoalId())
                && same(g.targetValue(), old.targetValue()) && same(weight, old.weight());
    }

    private static boolean same(BigDecimal x, BigDecimal y) {
        return x == null ? y == null : y != null && x.compareTo(y) == 0;
    }

    /**
     * Reopens the submitted or approved individual goals of an appraisal (PPL-P2C-08): the line manager
     * ({@code hr.appraisal.review}, never on their own appraisal) or HR ({@code hr.appraisal.update}); the employee
     * cannot. A cycle appraisal while the cycle is in GOAL_SETTING or MID_REVIEW; a probation appraisal until the
     * manager review is submitted. The reason (1..500) is required. The goals go back to RETURNED (a pending
     * {@code hr.APPRAISAL_GOALS} approval is cancelled) to be edited and submitted again. Audited; the employee (and
     * the manager when HR reopens) is notified.
     */
    @HrTransactional
    public AppraisalView reopenGoals(UUID id, String reason, Integer version) {
        AppraisalView a = requireManage(id);
        boolean hr = isHr(a);
        AppraisalCycleService.checkVersion(a.version(), version);
        String r = reason == null ? "" : reason.strip();
        if (r.isEmpty() || r.length() > 500) {
            throw ApiException.unprocessable("reason-required", "Give the reason for reopening (1..500 characters)");
        }
        boolean open;
        if (a.probation()) {
            open = !a.closed() && records.reviews(id).stream()
                    .noneMatch(x -> "MANAGER".equals(x.reviewerType()) && "SUBMITTED".equals(x.status()));
        } else {
            open = !a.closed() && a.cycleId() != null
                    && List.of("GOAL_SETTING", "MID_REVIEW").contains(records.cycle(a.cycleId()).phase());
        }
        if (!open) {
            throw ApiException.conflict("goals-reopen-closed", "The goals can no longer be reopened");
        }
        if (!List.of("APPROVED", "SUBMITTED").contains(a.goalsStatus())) {
            throw ApiException.conflict("goals-not-submitted", "Only submitted or approved goals are reopened");
        }
        UUID pending = db.jdbc().sql("select goals_workflow_instance_id from hr.appraisal where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", id).query(UUID.class).optional().orElse(null);
        if ("SUBMITTED".equals(a.goalsStatus()) && pending != null) {
            workflow.cancelByOwner(pending, "Goals reopened: " + r);
        }
        List<GoalView> before = records.activeGoalsOfAppraisal(id);
        db.jdbc().sql("""
                        update hr.appraisal set goals_status = 'RETURNED', goals_reopen_reason = :r,
                               goals_workflow_instance_id = null, updated_by = :actor, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("r", r).param("actor", actor()).param("t", tenant()).param("id", id).update();
        audit.record(new BusinessAction("APPRAISAL_GOALS_REOPENED", "hr", AppraisalCatalogues.SUBJECT_TYPE, id,
                a.legalEntityId(), Map.of("reason", r, "by", hr ? "HR" : "MANAGER", "goalsBefore",
                        String.join(" | ", before.stream().map(g -> g.id() + ":" + g.title()).toList()))));
        Map<String, Object> payload = Map.of("cycleCode", a.cycleCode() == null ? "" : a.cycleCode());
        int v = a.version() + 1;
        notifications.send(new SendRequest(AppraisalNotificationTemplates.GOALS_REOPENED, "hr",
                new Recipients(null, List.of(Audience.employee(a.employmentId()))), payload,
                AppraisalCatalogues.SUBJECT_TYPE, id, "/people/me/appraisals/" + id, "goals-reopened:" + id + ":" + v,
                null));
        if (hr && a.reviewerEmploymentId() != null) {
            notifications.send(new SendRequest(AppraisalNotificationTemplates.GOALS_REOPENED, "hr",
                    new Recipients(null, List.of(Audience.employee(a.reviewerEmploymentId()))), payload,
                    AppraisalCatalogues.SUBJECT_TYPE, id, "/people/appraisals/" + id,
                    "goals-reopened-manager:" + id + ":" + v, null));
        }
        return records.appraisal(id);
    }

    /**
     * Submits the goals: the employee's proposal goes to the line manager ({@code hr.APPRAISAL_GOALS}); goals set by
     * the manager or HR are approved at once. Weights of the scored goals (KPIs and objectives) total 100, or are all
     * empty (equal shares).
     */
    @HrTransactional
    public AppraisalView submitGoals(UUID id, Actor actor, Integer version) {
        AppraisalView a = require(id, actor);
        AppraisalCycleService.checkVersion(a.version(), version);
        if (a.closed() || !List.of("DRAFT", "RETURNED").contains(a.goalsStatus())) {
            throw ApiException.conflict("goals-locked", "The goals were already submitted");
        }
        TemplateView t = config.template(a.templateId());
        List<GoalView> scored = records.activeGoalsOfAppraisal(id).stream()
                .filter(g -> !"KEY_RESULT".equals(g.goalKind())).toList();
        if (t.goalWeight().signum() > 0 && scored.isEmpty()) {
            throw ApiException.unprocessable("goals-required", "Set at least one goal");
        }
        long weighted = scored.stream().filter(g -> g.weight() != null).count();
        if (weighted > 0 && (weighted != scored.size() || scored.stream().map(GoalView::weight)
                .reduce(BigDecimal.ZERO, BigDecimal::add).compareTo(AppraisalForm.HUNDRED) != 0)) {
            throw ApiException.unprocessable("goal-weights-must-total-100",
                    "Give every goal a weight, totalling 100%, or none (equal shares)");
        }
        if (actor != Actor.SELF) {
            setGoalsStatus(id, "APPROVED");
            return records.appraisal(id);
        }
        setGoalsStatus(id, "SUBMITTED");
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("cycleCode", a.cycleCode());
        summary.put("goalCount", scored.size());
        ApprovalSubjects.ofEmployment(db, summary, a.employmentId());
        UUID[] org = org(a.employmentId());
        var started = workflow.start(new StartRequest(AppraisalCatalogues.PROCESS_GOALS,
                AppraisalCatalogues.SUBJECT_TYPE, id, a.version() + 1, "appraisal-goals:" + id + ":" + (a.version() + 1),
                null, a.personId(), a.legalEntityId(), org[0], org[1], null, summary, Map.of(), Map.of()));
        db.jdbc().sql("update hr.appraisal set goals_workflow_instance_id = :w where tenant_id = :t and id = :id")
                .param("w", started.instanceId()).param("t", tenant()).param("id", id).update();
        return records.appraisal(id);
    }

    /** Workflow outcome of {@code hr.APPRAISAL_GOALS}. */
    @HrTransactional
    public Map<String, Object> applyGoalsOutcome(UUID id, String outcome) {
        AppraisalView a = records.appraisal(id);
        if (!"SUBMITTED".equals(a.goalsStatus())) {
            return Map.of("goalsStatus", a.goalsStatus(), "ignored", true);
        }
        String status = switch (outcome) {
            case "APPROVED" -> "APPROVED";
            case "REJECTED" -> "RETURNED";
            default -> "DRAFT";
        };
        setGoalsStatus(id, status);
        return Map.of("goalsStatus", status);
    }

    private void setGoalsStatus(UUID id, String status) {
        db.jdbc().sql("""
                        update hr.appraisal set goals_status = :s, updated_by = :actor, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("s", status).param("actor", actor()).param("t", tenant()).param("id", id).update();
    }

    /**
     * A progress check-in of a goal or key result (mid-year review, OKR progress; BR-PPL-091): updates the goal's
     * actual value and progress; a key result's progress rolls up to its objective (average of its key results).
     */
    @HrTransactional
    public GoalView checkin(UUID id, UUID goalId, Actor actor, CheckinInput in) {
        AppraisalView a = require(id, actor);
        if (a.closed()) {
            throw ApiException.conflict("appraisal-closed", "The appraisal is closed");
        }
        GoalView g = records.goal(goalId);
        if (!id.equals(g.appraisalId())) {
            throw ApiException.notFound("Goal", goalId);
        }
        if (!g.active()) {
            throw ApiException.conflict("goal-superseded", "The goal was replaced; record progress on its successor");
        }
        if (in.progressPct() != null && (in.progressPct().signum() < 0
                || in.progressPct().compareTo(BigDecimal.valueOf(1000)) > 0)) {
            throw ApiException.unprocessable("invalid-progress", "Progress lies in 0..1000 %");
        }
        BigDecimal progress = in.progressPct();
        if (progress == null && in.actualValue() != null && g.targetValue() != null && g.targetValue().signum() != 0) {
            progress = in.actualValue().multiply(AppraisalForm.HUNDRED).divide(g.targetValue(), 2, RoundingMode.HALF_UP)
                    .max(BigDecimal.ZERO).min(BigDecimal.valueOf(1000));
        }
        db.jdbc().sql("""
                        insert into hr.kpi_goal_checkin (tenant_id, id, goal_id, checkin_date, actual_value,
                               progress_pct, comment, recorded_by, created_by)
                        values (:t, :id, :g, :d, :v, :p, :c, :actor, :actor)""")
                .param("t", tenant()).param("id", Ids.newId()).param("g", goalId)
                .param("d", in.checkinDate() == null ? clock.today() : in.checkinDate()).param("v", in.actualValue())
                .param("p", progress).param("c", AppraisalConfigService.trim(in.comment())).param("actor", actor())
                .update();
        db.jdbc().sql("""
                        update hr.kpi_goal set actual_value = coalesce(:v, actual_value),
                               progress_pct = coalesce(:p, progress_pct), updated_by = :actor, version = version + 1
                         where tenant_id = :t and id = :g""")
                .param("v", in.actualValue()).param("p", progress).param("actor", actor()).param("t", tenant())
                .param("g", goalId).update();
        if ("KEY_RESULT".equals(g.goalKind()) && g.parentGoalId() != null) {
            db.jdbc().sql("""
                            update hr.kpi_goal o set progress_pct = (select round(avg(coalesce(k.progress_pct, 0)), 2)
                                     from hr.kpi_goal k where k.tenant_id = o.tenant_id and k.parent_goal_id = o.id
                                      and k.goal_kind = 'KEY_RESULT'),
                                   updated_by = :actor, version = version + 1
                             where o.tenant_id = :t and o.id = :p""")
                    .param("actor", actor()).param("t", tenant()).param("p", g.parentGoalId()).update();
        }
        return records.goal(goalId);
    }

    // ================================================================================================ reviews

    /**
     * Saves (and with {@code submit} submits) a review. SELF: in the self-review phase (any open state of a probation
     * appraisal). MANAGER: in the manager-review phase; the submitted score proposes the rating, and a probation
     * appraisal needs the PASS / FAIL recommendation. PEER: the reviewer named for this appraisal.
     */
    @HrTransactional
    public ReviewView review(UUID id, String reviewerType, ReviewInput in, boolean submit) {
        String type = reviewerType == null ? "" : reviewerType.toUpperCase(Locale.ROOT);
        AppraisalView a = switch (type) {
            case "SELF" -> require(id, Actor.SELF);
            case "MANAGER" -> require(id, Actor.MANAGER);
            case "PEER" -> records.appraisal(id);
            default -> throw ApiException.unprocessable("invalid-reviewer-type", "SELF, MANAGER or PEER");
        };
        if (a.closed() || "CALIBRATION".equals(a.status())) {
            throw ApiException.conflict("appraisal-locked", "The reviews of this appraisal are closed");
        }
        if ("SELF".equals(type) && !a.probation() && !"SELF_REVIEW".equals(a.status())) {
            throw ApiException.conflict("invalid-phase", "The self review is open in the self-review phase");
        }
        if ("MANAGER".equals(type) && !a.probation() && !"MANAGER_REVIEW".equals(a.status())) {
            throw ApiException.conflict("invalid-phase", "The manager review is open in the manager-review phase");
        }
        UUID reviewer = switch (type) {
            case "SELF" -> a.employmentId();
            case "MANAGER" -> a.reviewerEmploymentId();
            default -> peerReviewer(a);
        };
        ReviewView existing = records.reviews(id).stream()
                .filter(r -> r.reviewerType().equals(type)
                        && ("MANAGER".equals(type) || java.util.Objects.equals(r.reviewerEmploymentId(), reviewer)))
                .findFirst().orElse(null);
        if ("PEER".equals(type) && existing == null) {
            throw ApiException.notFound("Peer review", id);
        }
        if (existing != null && "SUBMITTED".equals(existing.status())) {
            throw ApiException.conflict("review-submitted", "The review was already submitted");
        }
        if (existing != null) {
            AppraisalCycleService.checkVersion(existing.version(), in.version());
        }
        TemplateView t = config.template(a.templateId());
        AppraisalForm form = t.form();
        Map<String, BigDecimal> gs = in.goalScores() == null ? Map.of() : in.goalScores();
        Map<String, BigDecimal> cs = in.competencyScores() == null ? Map.of() : in.competencyScores();
        List<GoalView> scored = records.activeGoalsOfAppraisal(id).stream()
                .filter(g -> !"KEY_RESULT".equals(g.goalKind())).toList();
        List<WeightedGoal> goals = scored.stream().map(g -> new WeightedGoal(g.id().toString(), g.weight())).toList();
        for (BigDecimal s : concat(gs, cs)) {
            if (s != null) {
                try {
                    form.checkScore(s);
                } catch (IllegalArgumentException e) {
                    throw ApiException.unprocessable("invalid-score", e.getMessage());
                }
            }
        }
        String rec = in.recommendation() == null ? null : in.recommendation().toUpperCase(Locale.ROOT);
        if (rec != null && !List.of("PASS", "FAIL").contains(rec)) {
            throw ApiException.unprocessable("invalid-recommendation", "The recommendation is PASS or FAIL");
        }
        BigDecimal overall = null;
        if (submit) {
            if (!a.probation() && t.goalWeight().signum() > 0 && !"APPROVED".equals(a.goalsStatus())
                    && !"PEER".equals(type)) {
                throw ApiException.unprocessable("goals-not-approved", "The goals are not approved yet");
            }
            try {
                overall = form.overall(goals, gs, cs);
            } catch (IllegalArgumentException e) {
                String msg = e.getMessage();
                int colon = msg.indexOf(':');
                throw ApiException.unprocessable(colon > 0 ? msg.substring(0, colon) : "invalid-scores", msg);
            }
            if ("MANAGER".equals(type) && a.probation() && rec == null) {
                throw ApiException.unprocessable("recommendation-required",
                        "A probation appraisal needs the PASS / FAIL recommendation");
            }
        }
        UUID reviewId = existing == null ? Ids.newId() : existing.id();
        if (existing == null) {
            db.jdbc().sql("""
                            insert into hr.appraisal_review (tenant_id, id, appraisal_id, reviewer_type,
                                   reviewer_employment_id, goal_scores, competency_scores, overall_score,
                                   recommendation, comment, status, submitted_at, created_by)
                            values (:t, :id, :a, :type, :rev, cast(:gs as jsonb), cast(:cs as jsonb), :o, :rec, :c,
                                    :st, case when :sub then now() end, :actor)""")
                    .param("t", tenant()).param("id", reviewId).param("a", id).param("type", type)
                    .param("rev", reviewer).param("gs", json.write(gs)).param("cs", json.write(cs))
                    .param("o", overall).param("rec", rec).param("c", AppraisalConfigService.trim(in.comment()))
                    .param("st", submit ? "SUBMITTED" : "DRAFT").param("sub", submit).param("actor", actor())
                    .update();
        } else {
            db.jdbc().sql("""
                            update hr.appraisal_review set goal_scores = cast(:gs as jsonb),
                                   competency_scores = cast(:cs as jsonb), overall_score = :o, recommendation = :rec,
                                   comment = :c, status = :st, submitted_at = case when :sub then now() end,
                                   reviewer_employment_id = :rev, updated_by = :actor, version = version + 1
                             where tenant_id = :t and id = :id""")
                    .param("gs", json.write(gs)).param("cs", json.write(cs)).param("o", overall).param("rec", rec)
                    .param("c", AppraisalConfigService.trim(in.comment())).param("st", submit ? "SUBMITTED" : "DRAFT")
                    .param("sub", submit).param("rev", reviewer).param("actor", actor()).param("t", tenant())
                    .param("id", reviewId).update();
        }
        if (submit && "SELF".equals(type)) {
            db.jdbc().sql("""
                            update hr.appraisal set self_score = :s, updated_by = :actor, version = version + 1
                             where tenant_id = :t and id = :id""")
                    .param("s", overall).param("actor", actor()).param("t", tenant()).param("id", id).update();
        }
        if (submit && "MANAGER".equals(type)) {
            String proposed = form.rating(overall).map(AppraisalForm.RatingBand::code).orElse(null);
            db.jdbc().sql("""
                            update hr.appraisal set manager_score = :s, proposed_rating_code = :r,
                                   recommendation = :rec, updated_by = :actor, version = version + 1
                             where tenant_id = :t and id = :id""")
                    .param("s", overall).param("r", proposed).param("rec", rec).param("actor", actor())
                    .param("t", tenant()).param("id", id).update();
        }
        return records.reviews(id).stream().filter(r -> r.id().equals(reviewId)).findFirst().orElseThrow();
    }

    private UUID peerReviewer(AppraisalView a) {
        List<UUID> mine = self.require(PeoplePermissions.ESS_REQUEST).employmentIds();
        return db.jdbc().sql("""
                        select reviewer_employment_id from hr.appraisal_review
                         where tenant_id = :t and appraisal_id = :a and reviewer_type = 'PEER'
                           and reviewer_employment_id in (:e) limit 1""")
                .param("t", tenant()).param("a", a.id()).param("e", mine).query(UUID.class).optional()
                .orElseThrow(() -> ApiException.notFound("Peer review", a.id()));
    }

    /** Most peers asked for one appraisal (PPL-P2C-06). */
    static final int MAX_PEERS = 10;

    /**
     * Asks colleagues for a peer / 360 review (BR-PPL-092, optional; PPL-P2C-06): the line manager or HR, on a cycle
     * appraisal of a cycle with peer reviews enabled, from GOAL_SETTING to the end of MANAGER_REVIEW. A peer is an
     * active employee of the tenant, neither the appraisee (any of their employments) nor the reviewing manager; at
     * most {@value #MAX_PEERS} per appraisal. Each new peer is notified. Peer reviews are reference only: never scored.
     */
    @HrTransactional
    public List<ReviewView> addPeers(UUID id, List<UUID> employmentIds) {
        AppraisalView a = requireManage(id);
        if (a.probation()) {
            throw ApiException.unprocessable("peer-review-probation", "A probation appraisal has no peer review");
        }
        CycleView c = a.cycleId() == null ? null : records.cycle(a.cycleId());
        if (c == null || !c.peerReviewEnabled()) {
            throw ApiException.unprocessable("peer-review-disabled", "Peer reviews are not enabled for this cycle");
        }
        if (a.closed() || "CALIBRATION".equals(a.status())
                || !List.of("GOAL_SETTING", "MID_REVIEW", "SELF_REVIEW", "MANAGER_REVIEW").contains(c.phase())) {
            throw ApiException.conflict("peer-assignment-closed", "Peers are named from goal setting to the end of "
                    + "the manager review");
        }
        Set<UUID> asked = new java.util.LinkedHashSet<>(employmentIds == null ? List.of() : employmentIds);
        asked.remove(null);
        Set<UUID> existing = new HashSet<>(records.reviews(id).stream().filter(r -> "PEER".equals(r.reviewerType()))
                .map(ReviewView::reviewerEmploymentId).toList());
        asked.removeAll(existing);
        if (existing.size() + asked.size() > MAX_PEERS) {
            throw ApiException.unprocessable("too-many-peers", "At most " + MAX_PEERS + " peers per appraisal");
        }
        for (UUID e : asked) {
            Map<String, Object> peer = db.jdbc().sql("""
                            select e.person_id, e.status from hr.employment e where e.tenant_id = :t and e.id = :e""")
                    .param("t", tenant()).param("e", e).query().listOfRows().stream().findFirst().orElse(null);
            if (peer == null || !"ACTIVE".equals(peer.get("status"))) {
                throw ApiException.unprocessable("invalid-peer", "Peer " + e + " is not an active employee");
            }
            if (a.personId().equals(peer.get("person_id"))) {
                throw ApiException.unprocessable("invalid-peer", "The employee is not their own peer");
            }
            if (e.equals(a.reviewerEmploymentId())) {
                throw ApiException.unprocessable("invalid-peer", "The reviewing manager is not a peer");
            }
        }
        for (UUID e : asked) {
            UUID reviewId = Ids.newId();
            int added = db.jdbc().sql("""
                            insert into hr.appraisal_review (tenant_id, id, appraisal_id, reviewer_type,
                                   reviewer_employment_id, created_by)
                            values (:t, :id, :a, 'PEER', :e, :actor) on conflict do nothing""")
                    .param("t", tenant()).param("id", reviewId).param("a", id).param("e", e)
                    .param("actor", actor()).update();
            if (added > 0) {
                notifications.send(new SendRequest(AppraisalNotificationTemplates.PEER_REVIEW_REQUESTED, "hr",
                        new Recipients(null, List.of(Audience.employee(e))),
                        Map.of("cycleCode", a.cycleCode() == null ? "" : a.cycleCode()), "hr.appraisal_review",
                        reviewId, "/people/me/peer-reviews/" + reviewId, "peer-review:" + reviewId, null));
            }
        }
        return records.reviews(id).stream().filter(r -> "PEER".equals(r.reviewerType())).toList();
    }

    /** Withdraws a peer request that is not submitted yet (PPL-P2C-06): the line manager or HR. */
    @HrTransactional
    public void removePeer(UUID id, UUID reviewId) {
        AppraisalView a = requireManage(id);
        ReviewView r = records.reviews(id).stream()
                .filter(x -> x.id().equals(reviewId) && "PEER".equals(x.reviewerType())).findFirst()
                .orElseThrow(() -> ApiException.notFound("Peer review", reviewId));
        if (a.closed()) {
            throw ApiException.conflict("appraisal-closed", "The appraisal is closed");
        }
        if ("SUBMITTED".equals(r.status())) {
            throw ApiException.conflict("peer-review-submitted", "A submitted peer review stays");
        }
        db.jdbc().sql("delete from hr.appraisal_review where tenant_id = :t and id = :id and status <> 'SUBMITTED'")
                .param("t", tenant()).param("id", reviewId).update();
        touch(id);
    }

    /** A goal as a peer reads it: what was agreed, no progress (PPL-P2C-06). */
    public record PeerGoal(UUID id, UUID parentGoalId, String goalKind, String title, String description, String unit,
            BigDecimal targetValue, BigDecimal weight) {
    }

    /**
     * The minimum a peer needs to write the review (PPL-P2C-06, data minimisation): who is appraised (name, number,
     * job title, unit), the cycle and its deadlines, the form, the approved goals and the peer's own review. Never
     * check-ins or actuals, other reviews, scores, ratings, recommendation or pay.
     */
    public record PeerReviewContext(UUID reviewId, UUID appraisalId, String employeeNo, String employeeName,
            String jobTitle, String orgUnit, String cycleCode, String cycleName, LocalDate periodStart,
            LocalDate periodEnd, LocalDate selfReviewDue, LocalDate managerReviewDue, String appraisalStatus,
            TemplateView template, List<PeerGoal> goals, ReviewView review) {
    }

    /** The peer review asked of the current user, with its context (404 when it is not theirs). */
    @HrTransactional(readOnly = true)
    public PeerReviewContext myPeerReview(UUID reviewId) {
        List<UUID> mine = self.require(PeoplePermissions.ESS_REQUEST).employmentIds();
        UUID appraisalId = db.jdbc().sql("""
                        select r.appraisal_id from hr.appraisal_review r
                         where r.tenant_id = :t and r.id = :id and r.reviewer_type = 'PEER'
                           and r.reviewer_employment_id in (:e)""")
                .param("t", tenant()).param("id", reviewId).param("e", mine).query(UUID.class).optional()
                .orElseThrow(() -> ApiException.notFound("Peer review", reviewId));
        AppraisalView a = records.appraisal(appraisalId);
        if ("CANCELLED".equals(a.status())) {
            throw ApiException.notFound("Peer review", reviewId);
        }
        CycleView c = a.cycleId() == null ? null : records.cycle(a.cycleId());
        LocalDate today = clock.today();
        UUID[] place = db.jdbc().sql("select pa.org_unit_id, pa.job_title_id from "
                        + EmployeeAccess.EMPLOYMENT_SCOPE_JOIN + " where e.tenant_id = :t and e.id = :e")
                .param("t", tenant()).param("e", a.employmentId()).param("asOf", today)
                .query((rs, n) -> new UUID[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)}).optional()
                .orElse(new UUID[2]);
        String unit = place[0] == null ? null : orgStructure.stream().findFirst()
                .flatMap(o -> o.find(place[0], today)).map(OrgStructure.OrgUnitInfo::name).orElse(null);
        String title = place[1] == null ? null : java.util.Optional.ofNullable(jobs.getIfAvailable())
                .map(j -> j.jobTitles(List.of(place[1])).get(place[1])).map(JobCatalogue.JobTitle::nameVi)
                .orElse(null);
        List<PeerGoal> goals = "APPROVED".equals(a.goalsStatus()) || a.probation()
                ? records.activeGoalsOfAppraisal(appraisalId).stream().map(g -> new PeerGoal(g.id(), g.parentGoalId(),
                        g.goalKind(), g.title(), g.description(), g.unit(), g.targetValue(), g.weight())).toList()
                : List.of();
        ReviewView review = records.reviews(appraisalId).stream().filter(x -> x.id().equals(reviewId)).findFirst()
                .orElseThrow();
        return new PeerReviewContext(reviewId, appraisalId, a.employeeNo(), a.employeeName(), title, unit,
                a.cycleCode(), c == null ? null : c.name(), a.periodStart(), a.periodEnd(),
                c == null ? null : c.selfReviewDue(), c == null ? null : c.managerReviewDue(), a.status(),
                config.template(a.templateId()), goals, review);
    }

    // ================================================================================================ closing

    /** The employee confirms having seen the final result, with an optional comment. */
    @HrTransactional
    public AppraisalView acknowledge(UUID id, String comment) {
        AppraisalView a = requireOwn(id);
        if (!"FINALISED".equals(a.status())) {
            throw ApiException.conflict("not-finalised", "Only a final result can be acknowledged");
        }
        if (a.acknowledgedAt() != null) {
            throw ApiException.conflict("already-acknowledged", "The result was already acknowledged");
        }
        db.jdbc().sql("""
                        update hr.appraisal set acknowledged_at = now(), employee_comment = :c, updated_by = :actor,
                               version = version + 1 where tenant_id = :t and id = :id""")
                .param("c", AppraisalConfigService.trim(comment)).param("actor", actor()).param("t", tenant())
                .param("id", id).update();
        return records.appraisal(id);
    }

    @HrTransactional
    public AppraisalView cancel(UUID id, Integer version) {
        AppraisalView a = require(id, Actor.HR);
        AppraisalCycleService.checkVersion(a.version(), version);
        if (a.closed()) {
            throw ApiException.conflict("appraisal-closed", "The appraisal is already closed");
        }
        db.jdbc().sql("""
                        update hr.appraisal set status = 'CANCELLED', updated_by = :actor, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("actor", actor()).param("t", tenant()).param("id", id).update();
        return records.appraisal(id);
    }

    // ================================================================================================ probation

    /**
     * Starts the probation appraisal of a contract with probation (BR-PPL-094): a PROBATION template, period = the
     * probation, reviewer = the line manager unless named. One live probation appraisal per contract.
     */
    @HrTransactional
    public AppraisalView startProbation(UUID contractId, ProbationStart in) {
        ContractView c = contracts.require(contractId);
        access.require(PeoplePermissions.APPRAISAL_UPDATE, c.employmentId(), clock.today());
        if (!c.hasProbation()) {
            throw ApiException.unprocessable("no-probation", "Contract " + c.contractNo() + " has no probation");
        }
        if (c.probationResult() != null) {
            throw ApiException.conflict("probation-result-recorded", "The probation result is already recorded");
        }
        if (!List.of("ACTIVE", "DRAFT").contains(c.status())) {
            throw ApiException.unprocessable("invalid-contract-status", "The contract is " + c.status());
        }
        TemplateView t = in.templateId() == null ? null : config.template(in.templateId());
        if (t == null || !"PROBATION".equals(t.templateType()) || !t.active()) {
            throw ApiException.unprocessable("invalid-template", "Use an active PROBATION template");
        }
        boolean live = db.jdbc().sql("""
                        select exists (select 1 from hr.appraisal where tenant_id = :t and contract_id = :c
                                        and status <> 'CANCELLED')""")
                .param("t", tenant()).param("c", contractId).query(Boolean.class).single();
        if (live) {
            throw ApiException.conflict("probation-appraisal-exists", "The probation of " + c.contractNo()
                    + " is already being appraised");
        }
        UUID reviewer = in.reviewerEmploymentId() != null ? in.reviewerEmploymentId() : db.jdbc().sql(
                        "select pa.manager_employment_id from " + EmployeeAccess.EMPLOYMENT_SCOPE_JOIN
                        + " where e.tenant_id = :t and e.id = :e")
                .param("t", tenant()).param("e", c.employmentId()).param("asOf", clock.today())
                .query(UUID.class).optional().orElse(null);
        UUID id = Ids.newId();
        String code = "PROBATION-" + c.contractNo();
        long n = db.jdbc().sql("""
                        select count(*) from hr.appraisal where tenant_id = :t and employment_id = :e
                           and cycle_code like :code""")
                .param("t", tenant()).param("e", c.employmentId()).param("code", code + "%").query(Long.class)
                .single();
        db.jdbc().sql("""
                        insert into hr.appraisal (tenant_id, id, employment_id, appraisal_type, cycle_code,
                               period_start, period_end, reviewer_employment_id, status, template_id, contract_id,
                               created_by)
                        values (:t, :id, :e, 'PROBATION', :code, :ps, :pe, :rev, 'MANAGER_REVIEW', :tpl, :c,
                                :actor)""")
                .param("t", tenant()).param("id", id).param("e", c.employmentId())
                .param("code", n == 0 ? code : code + "-" + (n + 1)).param("ps", c.startDate())
                .param("pe", c.probationEndDate()).param("rev", reviewer).param("tpl", t.id()).param("c", contractId)
                .param("actor", actor()).update();
        return records.appraisal(id);
    }

    /** HR finalises a probation appraisal once the manager review is in; publishes AppraisalFinalised. */
    @HrTransactional
    public AppraisalView finaliseProbation(UUID id, Integer version) {
        AppraisalView a = require(id, Actor.HR);
        AppraisalCycleService.checkVersion(a.version(), version);
        if (!a.probation()) {
            throw ApiException.unprocessable("not-probation", "Cycle appraisals are finalised with their cycle");
        }
        if (a.closed()) {
            throw ApiException.conflict("appraisal-closed", "The appraisal is already closed");
        }
        if (a.managerScore() == null || a.recommendation() == null) {
            throw ApiException.unprocessable("manager-review-missing", "The manager review is not submitted");
        }
        db.jdbc().sql("""
                        update hr.appraisal set status = 'FINALISED', score = manager_score,
                               rating_code = proposed_rating_code, finalised_at = now(), finalised_by = :actor,
                               updated_by = :actor, version = version + 1 where tenant_id = :t and id = :id""")
                .param("actor", actor()).param("t", tenant()).param("id", id).update();
        AppraisalView done = records.appraisal(id);
        cycles.publish(done, config.template(done.templateId()));
        return done;
    }

    /**
     * Records the probation result of BR-PPL-052 from a finalised probation appraisal: the result is the appraisal's
     * recommendation; the PROBATION_RESULT decision, the next contract (passed probation agreement) and
     * {@code people.ProbationCompleted} follow the contract rules of {@link ProbationService}.
     */
    @HrTransactional
    public ProbationApplied applyProbationResult(UUID id, ProbationResultInput in) {
        AppraisalView a = require(id, Actor.HR);
        AppraisalCycleService.checkVersion(a.version(), in.version());
        if (!a.probation() || !"FINALISED".equals(a.status())) {
            throw ApiException.conflict("not-finalised", "Finalise the probation appraisal first");
        }
        if (a.probationDecisionId() != null) {
            throw ApiException.conflict("probation-result-recorded", "The probation result is already recorded");
        }
        ProbationService.Recorded r = probation.record(a.contractId(), new ProbationService.Result(
                a.recommendation(), in.resultDate(), in.signatoryName(), in.signatoryTitle(), in.nextContract(),
                in.endsOn(), in.lateReason()), true);
        db.jdbc().sql("""
                        update hr.appraisal set probation_decision_id = :d, updated_by = :actor, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("d", r.decisionId()).param("actor", actor()).param("t", tenant()).param("id", id).update();
        return new ProbationApplied(records.appraisal(id), r);
    }

    // ================================================================================================ access

    /**
     * The line manager ({@code hr.appraisal.review}, not on their own appraisal) or HR ({@code hr.appraisal.update})
     * steers the appraisal (PPL-P2C-06/08): 403 when neither is held, 404 out of scope.
     */
    AppraisalView requireManage(UUID id) {
        appraisalAccess.requireAnyOf(AppraisalAccess.MANAGE);
        AppraisalView a = records.appraisal(id);
        return isHr(a) ? a : require(id, Actor.MANAGER);
    }

    private boolean isHr(AppraisalView a) {
        return access.can(PeoplePermissions.APPRAISAL_UPDATE, a.employmentId(), clock.today())
                && !ownEmployments().contains(a.employmentId());
    }

    /** Loads the appraisal and checks the actor may act on it (404 when not). */
    AppraisalView require(UUID id, Actor actor) {
        if (actor == Actor.SELF) {
            return requireOwn(id);
        }
        AppraisalView a = records.appraisal(id);
        LocalDate today = clock.today();
        String permission = actor == Actor.HR ? PeoplePermissions.APPRAISAL_UPDATE : PeoplePermissions.APPRAISAL_REVIEW;
        if (!access.can(permission, a.employmentId(), today)) {
            throw ApiException.notFound("Appraisal", id);
        }
        if (actor == Actor.MANAGER && ownEmployments().contains(a.employmentId())) {
            throw ApiException.unprocessable("own-appraisal", "Nobody reviews their own appraisal as manager");
        }
        return a;
    }

    private AppraisalView requireOwn(UUID id) {
        List<UUID> mine = self.require(PeoplePermissions.ESS_REQUEST).employmentIds();
        AppraisalView a = records.appraisal(id);
        if (!mine.contains(a.employmentId())) {
            throw ApiException.notFound("Appraisal", id);
        }
        return a;
    }

    private Set<UUID> ownEmployments() {
        return authz.scopeFor(PeoplePermissions.ESS_VIEW, clock.today()).employmentIds();
    }

    private UUID[] org(UUID employmentId) {
        return db.jdbc().sql("select pa.org_unit_id, pa.location_id from " + EmployeeAccess.EMPLOYMENT_SCOPE_JOIN
                        + " where e.tenant_id = :t and e.id = :e")
                .param("t", tenant()).param("e", employmentId).param("asOf", clock.today())
                .query((rs, n) -> new UUID[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)}).optional()
                .orElse(new UUID[2]);
    }

    private void touch(UUID id) {
        db.jdbc().sql("update hr.appraisal set updated_by = :actor, version = version + 1 where tenant_id = :t and id = :id")
                .param("actor", actor()).param("t", tenant()).param("id", id).update();
    }

    private static List<BigDecimal> concat(Map<String, BigDecimal> a, Map<String, BigDecimal> b) {
        List<BigDecimal> out = new ArrayList<>(a.values());
        out.addAll(b.values());
        return out;
    }

    private static UUID tenant() {
        return AppraisalConfigService.tenant();
    }

    private static UUID actor() {
        return AppraisalConfigService.actor();
    }
}
