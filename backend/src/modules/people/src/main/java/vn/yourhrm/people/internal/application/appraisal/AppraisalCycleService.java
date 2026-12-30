package vn.yourhrm.people.internal.application.appraisal;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import vn.yourhrm.core.api.OrgStructure;
import vn.yourhrm.people.api.AppraisalFinalised;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.EmployeeAccess;
import vn.yourhrm.people.internal.application.appraisal.AppraisalConfigService.TemplateView;
import vn.yourhrm.people.internal.application.appraisal.AppraisalRecords.AppraisalView;
import vn.yourhrm.people.internal.application.appraisal.AppraisalRecords.CycleView;
import vn.yourhrm.people.internal.application.appraisal.AppraisalRecords.GoalView;
import vn.yourhrm.people.internal.domain.appraisal.AppraisalForm;
import vn.yourhrm.people.internal.domain.appraisal.AppraisalForm.Deviation;
import vn.yourhrm.people.internal.domain.appraisal.CyclePhase;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.HrJson;
import vn.yourhrm.people.internal.infra.HrOutbox;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Appraisal cycles (BR-PPL-090..093, process P6): configuration, launch over the population, phases with deadlines,
 * company / org-unit goals and their cascade (BR-PPL-091), calibration sessions and calibrated ratings against the
 * distribution guide (BR-PPL-092), and the finalisation that locks every rating and publishes
 * {@code people.AppraisalFinalised} per appraisal (BR-PPL-093, OUT-27).
 */
@Service
public class AppraisalCycleService {

    /** Rating distribution: deviations beyond this many percentage points of the guide are reported. */
    static final BigDecimal GUIDE_TOLERANCE = BigDecimal.valueOf(5);

    public record CycleInput(UUID legalEntityId, String code, String name, String cycleType, LocalDate periodStart,
            LocalDate periodEnd, UUID templateId, Map<String, Object> population, LocalDate goalSettingDue,
            LocalDate midReviewDue, LocalDate selfReviewDue, LocalDate managerReviewDue, LocalDate calibrationDue,
            Boolean peerReviewEnabled, Integer version) {
    }

    public record GoalInput(String goalLevel, UUID orgUnitId, UUID parentGoalId, UUID kpiId, String goalKind,
            String title, String description, String unit, BigDecimal targetValue, BigDecimal weight,
            Integer sortOrder) {
    }

    public record Launched(CycleView cycle, int created, int skippedExisting) {
    }

    public record Distribution(UUID cycleId, int total, Map<String, Integer> counts, List<Deviation> deviations) {
    }

    public record SessionInput(String name, UUID orgUnitId, LocalDate sessionDate, String participants,
            String notes) {
    }

    public record SessionView(UUID id, UUID cycleId, String name, UUID orgUnitId, LocalDate sessionDate,
            String participants, String notes, String status) {
    }

    public record CalibrateInput(String ratingCode, BigDecimal score, UUID sessionId, String reason,
            Integer version) {
    }

    public record Finalised(CycleView cycle, int finalised, List<Deviation> deviations) {
    }

    private final HrDb db;
    private final HrJson json;
    private final HrOutbox outbox;
    private final AppraisalRecords records;
    private final AppraisalConfigService config;
    private final EmployeeAccess access;
    private final BusinessClock clock;
    private final ObjectProvider<OrgStructure> orgStructure;
    private final AppraisalAccess appraisalAccess;

    public AppraisalCycleService(HrDb db, HrJson json, HrOutbox outbox, AppraisalRecords records,
            AppraisalConfigService config, EmployeeAccess access, BusinessClock clock,
            ObjectProvider<OrgStructure> orgStructure, AppraisalAccess appraisalAccess) {
        this.appraisalAccess = appraisalAccess;
        this.db = db;
        this.json = json;
        this.outbox = outbox;
        this.records = records;
        this.config = config;
        this.access = access;
        this.clock = clock;
        this.orgStructure = orgStructure;
    }

    // ================================================================================================ cycles

    @HrTransactional(readOnly = true)
    public List<CycleView> list(String phase, Integer year) {
        return records.cycles(phase, year);
    }

    @HrTransactional(readOnly = true)
    public CycleView get(UUID id) {
        return records.cycle(id);
    }

    @HrTransactional
    public CycleView create(CycleInput in) {
        CycleInput v = validated(in);
        UUID id = Ids.newId();
        try {
            db.jdbc().sql("""
                            insert into hr.appraisal_cycle (tenant_id, id, legal_entity_id, code, name, cycle_type,
                                   period_start, period_end, template_id, population, goal_setting_due,
                                   mid_review_due, self_review_due, manager_review_due, calibration_due,
                                   peer_review_enabled, created_by)
                            values (:t, :id, :le, :code, :name, :type, :ps, :pe, :tpl, cast(:pop as jsonb), :d1, :d2,
                                    :d3, :d4, :d5, :peer, :actor)""")
                    .param("t", tenant()).param("id", id).param("le", v.legalEntityId()).param("code", v.code())
                    .param("name", v.name()).param("type", v.cycleType()).param("ps", v.periodStart())
                    .param("pe", v.periodEnd()).param("tpl", v.templateId()).param("pop", json.write(v.population()))
                    .param("d1", v.goalSettingDue()).param("d2", v.midReviewDue()).param("d3", v.selfReviewDue())
                    .param("d4", v.managerReviewDue()).param("d5", v.calibrationDue())
                    .param("peer", Boolean.TRUE.equals(v.peerReviewEnabled())).param("actor", actor()).update();
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("duplicate-code", "Cycle code " + v.code() + " already exists");
        }
        return records.cycle(id);
    }

    /** Before launch everything may change; afterwards only the name and the phase deadlines. */
    @HrTransactional
    public CycleView update(UUID id, CycleInput in) {
        CycleView c = records.cycle(id);
        checkVersion(c.version(), in.version());
        if (!CyclePhase.PLANNING.name().equals(c.phase())) {
            CycleInput v = validatedDeadlines(c.periodStart(), c.periodEnd(), in);
            db.jdbc().sql("""
                            update hr.appraisal_cycle set name = coalesce(:name, name), goal_setting_due = :d1,
                                   mid_review_due = :d2, self_review_due = :d3, manager_review_due = :d4,
                                   calibration_due = :d5, updated_by = :actor, version = version + 1
                             where tenant_id = :t and id = :id""")
                    .param("name", AppraisalConfigService.trim(in.name())).param("d1", v.goalSettingDue())
                    .param("d2", v.midReviewDue()).param("d3", v.selfReviewDue()).param("d4", v.managerReviewDue())
                    .param("d5", v.calibrationDue()).param("actor", actor()).param("t", tenant()).param("id", id)
                    .update();
            return records.cycle(id);
        }
        CycleInput v = validated(new CycleInput(in.legalEntityId(), c.code(), in.name(), in.cycleType(),
                in.periodStart(), in.periodEnd(), in.templateId(), in.population(), in.goalSettingDue(),
                in.midReviewDue(), in.selfReviewDue(), in.managerReviewDue(), in.calibrationDue(),
                in.peerReviewEnabled(), in.version()));
        db.jdbc().sql("""
                        update hr.appraisal_cycle set legal_entity_id = :le, name = :name, cycle_type = :type,
                               period_start = :ps, period_end = :pe, template_id = :tpl, population = cast(:pop as jsonb),
                               goal_setting_due = :d1, mid_review_due = :d2, self_review_due = :d3,
                               manager_review_due = :d4, calibration_due = :d5, peer_review_enabled = :peer,
                               updated_by = :actor, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("le", v.legalEntityId()).param("name", v.name()).param("type", v.cycleType())
                .param("ps", v.periodStart()).param("pe", v.periodEnd()).param("tpl", v.templateId())
                .param("pop", json.write(v.population())).param("d1", v.goalSettingDue())
                .param("d2", v.midReviewDue()).param("d3", v.selfReviewDue()).param("d4", v.managerReviewDue())
                .param("d5", v.calibrationDue()).param("peer", Boolean.TRUE.equals(v.peerReviewEnabled()))
                .param("actor", actor()).param("t", tenant()).param("id", id).update();
        return records.cycle(id);
    }

    private CycleInput validated(CycleInput in) {
        String code = AppraisalConfigService.trim(in.code());
        String name = AppraisalConfigService.trim(in.name());
        if (code == null || name == null) {
            throw ApiException.unprocessable("required", "Code and name are required");
        }
        String type = in.cycleType() == null ? null : in.cycleType().toUpperCase(Locale.ROOT);
        if (type == null || !List.of("ANNUAL", "SEMI_ANNUAL", "QUARTERLY", "MONTHLY_KPI").contains(type)) {
            throw ApiException.unprocessable("invalid-cycle-type",
                    "The cycle type is ANNUAL, SEMI_ANNUAL, QUARTERLY or MONTHLY_KPI (probation appraisals are "
                            + "started from the probation contract)");
        }
        if (in.periodStart() == null || in.periodEnd() == null || in.periodEnd().isBefore(in.periodStart())) {
            throw ApiException.unprocessable("invalid-period", "The period start is on or before its end");
        }
        if ("MONTHLY_KPI".equals(type) && (in.periodStart().getDayOfMonth() != 1
                || !in.periodEnd().equals(in.periodStart().withDayOfMonth(in.periodStart().lengthOfMonth())))) {
            throw ApiException.unprocessable("invalid-period", "A monthly KPI cycle covers one calendar month");
        }
        if (in.templateId() == null) {
            throw ApiException.unprocessable("template-required", "Choose the appraisal template");
        }
        TemplateView t = config.template(in.templateId());
        if (!t.active() || "PROBATION".equals(t.templateType())) {
            throw ApiException.unprocessable("invalid-template", "Use an active, non-probation template");
        }
        Map<String, Object> pop = in.population() == null ? Map.of() : in.population();
        for (String k : pop.keySet()) {
            if (!List.of("orgUnitIds", "locationIds", "jobTitleIds", "hiredOnOrBefore").contains(k)) {
                throw ApiException.unprocessable("invalid-population", "Unknown population filter " + k);
            }
        }
        validatedDeadlines(in.periodStart(), in.periodEnd(), in);
        return new CycleInput(in.legalEntityId(), code, name, type, in.periodStart(), in.periodEnd(), in.templateId(),
                pop, in.goalSettingDue(), in.midReviewDue(), in.selfReviewDue(), in.managerReviewDue(),
                in.calibrationDue(), in.peerReviewEnabled(), in.version());
    }

    /** Phase deadlines are in phase order (any may be empty). */
    private static CycleInput validatedDeadlines(LocalDate start, LocalDate end, CycleInput in) {
        LocalDate prev = null;
        for (LocalDate d : new LocalDate[] {in.goalSettingDue(), in.midReviewDue(), in.selfReviewDue(),
                in.managerReviewDue(), in.calibrationDue()}) {
            if (d == null) {
                continue;
            }
            if (d.isBefore(start) || (prev != null && d.isBefore(prev))) {
                throw ApiException.unprocessable("invalid-deadlines",
                        "Phase deadlines follow the phase order and lie after the period start");
            }
            prev = d;
        }
        return in;
    }

    // ================================================================================================ launch / phases

    /**
     * Creates one appraisal per ACTIVE employment of the population on the launch day (primary assignment in the
     * org units / locations / job titles of the filter, hired on or before {@code hiredOnOrBefore}); the reviewer is
     * the line manager of the primary assignment. Phase PLANNING → GOAL_SETTING.
     */
    @HrTransactional
    public Launched launch(UUID id, int version) {
        CycleView c = records.cycle(id);
        checkVersion(c.version(), version);
        if (!CyclePhase.PLANNING.name().equals(c.phase())) {
            throw ApiException.conflict("invalid-phase", "Only a cycle in planning can be launched");
        }
        LocalDate asOf = clock.today().isAfter(c.periodEnd()) ? c.periodEnd() : clock.today();
        Map<String, Object> pop = c.population();
        List<UUID> orgUnits = uuids(pop.get("orgUnitIds"));
        List<UUID> locations = uuids(pop.get("locationIds"));
        List<UUID> jobTitles = uuids(pop.get("jobTitleIds"));
        LocalDate hiredBy = pop.get("hiredOnOrBefore") == null ? null
                : LocalDate.parse(pop.get("hiredOnOrBefore").toString());
        // CORE-P2-39: a listed org unit takes its whole subtree as of the launch date (core.api.OrgStructure)
        OrgStructure tree = orgStructure.getIfAvailable();
        if (tree != null && !orgUnits.isEmpty()) {
            Set<UUID> all = new LinkedHashSet<>(orgUnits);
            orgUnits.forEach(ou -> all.addAll(tree.subtreeIds(ou, asOf)));
            orgUnits = List.copyOf(all);
        }
        List<Object[]> population = db.jdbc().sql("select e.id, pa.manager_employment_id from "
                        + EmployeeAccess.EMPLOYMENT_SCOPE_JOIN + " " + """
                         where e.tenant_id = :t and e.status = 'ACTIVE'
                           and (cast(:le as uuid) is null or e.legal_entity_id = :le)
                           and (:noOu or pa.org_unit_id in (:ous))
                           and (:noLoc or pa.location_id in (:locs))
                           and (:noJob or pa.job_title_id in (:jobs))
                           and (cast(:hired as date) is null or e.hire_date <= :hired)
                           and e.hire_date <= :pe
                         order by e.employee_no""")
                .param("t", tenant()).param("asOf", asOf).param("le", c.legalEntityId())
                .param("noOu", orgUnits.isEmpty()).param("ous", orgUnits.isEmpty() ? List.of(Ids.newId()) : orgUnits)
                .param("noLoc", locations.isEmpty())
                .param("locs", locations.isEmpty() ? List.of(Ids.newId()) : locations)
                .param("noJob", jobTitles.isEmpty())
                .param("jobs", jobTitles.isEmpty() ? List.of(Ids.newId()) : jobTitles)
                .param("hired", hiredBy).param("pe", c.periodEnd())
                .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)}).list();
        int created = 0;
        int skipped = 0;
        for (Object[] row : population) {
            int n = db.jdbc().sql("""
                            insert into hr.appraisal (tenant_id, id, employment_id, appraisal_type, cycle_code,
                                   period_start, period_end, reviewer_employment_id, status, cycle_id, template_id,
                                   created_by)
                            values (:t, :id, :e, :type, :code, :ps, :pe, :rev, 'DRAFT', :c, :tpl, :actor)
                            on conflict (tenant_id, employment_id, cycle_code) do nothing""")
                    .param("t", tenant()).param("id", Ids.newId()).param("e", row[0]).param("type", c.cycleType())
                    .param("code", c.code()).param("ps", c.periodStart()).param("pe", c.periodEnd())
                    .param("rev", row[1]).param("c", c.id()).param("tpl", c.templateId()).param("actor", actor())
                    .update();
            if (n == 0) {
                skipped++;
            } else {
                created++;
            }
        }
        setPhase(c.id(), CyclePhase.GOAL_SETTING, "launched_at = now(), ");
        return new Launched(records.cycle(id), created, skipped);
    }

    /**
     * Moves the cycle forward to {@code target} (phases may be skipped, never reversed). Entering SELF_REVIEW opens
     * the self reviews, MANAGER_REVIEW the manager reviews; CALIBRATION needs every open appraisal manager-reviewed.
     * CLOSED goes through {@link #finalise}.
     */
    @HrTransactional
    public CycleView advance(UUID id, String target, int version) {
        CycleView c = records.cycle(id);
        checkVersion(c.version(), version);
        CyclePhase from = CyclePhase.valueOf(c.phase());
        CyclePhase to;
        try {
            to = CyclePhase.valueOf(target == null ? "" : target.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw ApiException.unprocessable("invalid-phase", "Unknown phase " + target);
        }
        if (from == CyclePhase.PLANNING) {
            throw ApiException.conflict("invalid-phase", "Launch the cycle first");
        }
        if (!from.canAdvanceTo(to) || to == CyclePhase.CLOSED || to == CyclePhase.CANCELLED) {
            throw ApiException.conflict("invalid-phase", "The cycle cannot move from " + from + " to " + to
                    + (to == CyclePhase.CLOSED ? " (finalise it)" : ""));
        }
        if (to.ordinal() >= CyclePhase.SELF_REVIEW.ordinal()) {
            moveAppraisals(c.id(), List.of("DRAFT"), "SELF_REVIEW");
        }
        if (to.ordinal() >= CyclePhase.MANAGER_REVIEW.ordinal()) {
            moveAppraisals(c.id(), List.of("DRAFT", "SELF_REVIEW"), "MANAGER_REVIEW");
        }
        if (to == CyclePhase.CALIBRATION) {
            List<String> missing = db.jdbc().sql("""
                            select e.employee_no from hr.appraisal a
                              join hr.employment e on e.tenant_id = a.tenant_id and e.id = a.employment_id
                             where a.tenant_id = :t and a.cycle_id = :c and a.status = 'MANAGER_REVIEW'
                               and a.manager_score is null order by 1""")
                    .param("t", tenant()).param("c", c.id()).query(String.class).list();
            if (!missing.isEmpty()) {
                throw ApiException.unprocessable("manager-reviews-missing", missing.size()
                        + " appraisal(s) have no submitted manager review; complete or cancel them first",
                        Map.of("employeeNos", missing));
            }
            moveAppraisals(c.id(), List.of("MANAGER_REVIEW"), "CALIBRATION");
        }
        setPhase(c.id(), to, "");
        return records.cycle(id);
    }

    private void moveAppraisals(UUID cycleId, List<String> from, String to) {
        db.jdbc().sql("""
                        update hr.appraisal set status = :to, updated_by = :actor, version = version + 1
                         where tenant_id = :t and cycle_id = :c and status in (:from)""")
                .param("to", to).param("actor", actor()).param("t", tenant()).param("c", cycleId)
                .param("from", from).update();
    }

    private void setPhase(UUID cycleId, CyclePhase phase, String extra) {
        db.jdbc().sql("update hr.appraisal_cycle set " + extra + """
                        phase = :ph, updated_by = :actor, version = version + 1 where tenant_id = :t and id = :id""")
                .param("ph", phase.name()).param("actor", actor()).param("t", tenant()).param("id", cycleId)
                .update();
    }

    @HrTransactional
    public CycleView cancel(UUID id, int version) {
        CycleView c = records.cycle(id);
        checkVersion(c.version(), version);
        if (CyclePhase.CLOSED.name().equals(c.phase()) || CyclePhase.CANCELLED.name().equals(c.phase())) {
            throw ApiException.conflict("invalid-phase", "A closed or cancelled cycle cannot be cancelled");
        }
        moveAppraisals(c.id(), List.of("DRAFT", "SELF_REVIEW", "MANAGER_REVIEW", "CALIBRATION"), "CANCELLED");
        setPhase(c.id(), CyclePhase.CANCELLED, "");
        return records.cycle(id);
    }

    // ================================================================================================ appraisals

    /** The appraisals of a cycle the user may see (union of the read scopes, PPL-P2C-05). */
    @HrTransactional(readOnly = true)
    public List<AppraisalView> appraisals(UUID cycleId, String status) {
        appraisalAccess.requireAnyHeld();
        records.cycle(cycleId);
        LocalDate today = clock.today();
        var scope = appraisalAccess.readScope(today);
        return db.jdbc().sql(AppraisalRecords.APPRAISAL_SELECT + " " + """
                          left join lateral (select x.org_unit_id, x.location_id from hr.assignment x
                                where x.tenant_id = e.tenant_id and x.employment_id = e.id
                                  and x.assignment_type = 'PRIMARY' and x.superseded_at is null
                                order by (x.valid_during @> cast(:asOf as date)) desc, x.valid_from desc limit 1) pa on true
                         where a.tenant_id = :t and a.cycle_id = :c and (cast(:st as text) is null or a.status = :st)
                           and""" + " " + scope.sql() + " order by e.employee_no")
                .param("t", tenant()).param("c", cycleId).param("st", status).param("asOf", today)
                .params(scope.params()).query((rs, n) -> AppraisalRecords.appraisal(rs)).list();
    }

    // ================================================================================================ goals

    @HrTransactional(readOnly = true)
    public List<GoalView> goals(UUID cycleId) {
        appraisalAccess.requireAnyHeld();
        records.cycle(cycleId);
        return records.cycleGoals(cycleId);
    }

    /** A company or org-unit goal of the cycle (BR-PPL-091), optionally under another one (cascade). */
    @HrTransactional
    public GoalView addGoal(UUID cycleId, GoalInput in) {
        CycleView c = records.cycle(cycleId);
        if (List.of("CLOSED", "CANCELLED").contains(c.phase())) {
            throw ApiException.conflict("invalid-phase", "The cycle is closed");
        }
        String level = in.goalLevel() == null ? null : in.goalLevel().toUpperCase(Locale.ROOT);
        if (!"COMPANY".equals(level) && !"ORG_UNIT".equals(level)) {
            throw ApiException.unprocessable("invalid-goal-level", "A cycle goal is COMPANY or ORG_UNIT");
        }
        if ("ORG_UNIT".equals(level) && in.orgUnitId() == null) {
            throw ApiException.unprocessable("org-unit-required", "An org-unit goal names its org unit");
        }
        if (in.parentGoalId() != null) {
            GoalView parent = records.goal(in.parentGoalId());
            if (!cycleId.equals(parent.cycleId()) || parent.appraisalId() != null
                    || ("COMPANY".equals(level) && !"COMPANY".equals(parent.goalLevel()))) {
                throw ApiException.unprocessable("invalid-parent-goal",
                        "A cycle goal cascades from a company / org-unit goal of the same cycle");
            }
        }
        String kind = kind(in.goalKind());
        if ("KEY_RESULT".equals(kind) && in.parentGoalId() == null) {
            throw ApiException.unprocessable("invalid-parent-goal", "A key result belongs to an objective");
        }
        UUID id = insertGoal(cycleId, null, level, "ORG_UNIT".equals(level) ? in.orgUnitId() : null, in, kind);
        return records.goal(id);
    }

    UUID insertGoal(UUID cycleId, UUID appraisalId, String level, UUID orgUnitId, GoalInput in, String kind) {
        String title = AppraisalConfigService.trim(in.title());
        if (title == null) {
            throw ApiException.unprocessable("required", "The goal title is required");
        }
        if (in.weight() != null && (in.weight().signum() < 0 || in.weight().compareTo(AppraisalForm.HUNDRED) > 0)) {
            throw ApiException.unprocessable("invalid-weight", "A weight lies in [0, 100]");
        }
        String unit = AppraisalConfigService.trim(in.unit());
        if (in.kpiId() != null) {
            var kpi = config.kpi(in.kpiId());
            if (!kpi.active()) {
                throw ApiException.unprocessable("kpi-inactive", "KPI " + kpi.code() + " is inactive");
            }
            unit = unit == null ? kpi.unit() : unit;
        }
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into hr.kpi_goal (tenant_id, id, cycle_id, appraisal_id, goal_level, org_unit_id,
                               parent_goal_id, kpi_id, goal_kind, title, description, unit, target_value, weight,
                               sort_order, created_by)
                        values (:t, :id, :c, :a, :lvl, :ou, :p, :kpi, :kind, :title, :d, :u, :target, :w, :sort,
                                :actor)""")
                .param("t", tenant()).param("id", id).param("c", cycleId).param("a", appraisalId)
                .param("lvl", level).param("ou", orgUnitId).param("p", in.parentGoalId()).param("kpi", in.kpiId())
                .param("kind", kind).param("title", title).param("d", AppraisalConfigService.trim(in.description()))
                .param("u", unit).param("target", in.targetValue()).param("w", in.weight())
                .param("sort", in.sortOrder() == null ? 0 : in.sortOrder()).param("actor", actor()).update();
        return id;
    }

    static String kind(String k) {
        String kind = k == null ? "KPI" : k.toUpperCase(Locale.ROOT);
        if (!List.of("KPI", "OBJECTIVE", "KEY_RESULT").contains(kind)) {
            throw ApiException.unprocessable("invalid-goal-kind", "The goal kind is KPI, OBJECTIVE or KEY_RESULT");
        }
        return kind;
    }

    /**
     * Cascades an org-unit goal to the people of that unit (BR-PPL-091): adds an individual goal under it (same
     * title, KPI, unit and target) to every appraisal of the cycle whose goals are still open and whose primary
     * assignment is in the unit. Appraisals that already have a goal under it are skipped.
     */
    @HrTransactional
    public int cascade(UUID cycleId, UUID goalId, BigDecimal weight) {
        GoalView g = records.goal(goalId);
        if (!cycleId.equals(g.cycleId()) || !"ORG_UNIT".equals(g.goalLevel())) {
            throw ApiException.unprocessable("invalid-goal", "Only an org-unit goal of this cycle is cascaded");
        }
        LocalDate asOf = clock.today();
        List<UUID> targets = db.jdbc().sql("select a.id from " + EmployeeAccess.EMPLOYMENT_SCOPE_JOIN + " " + """
                         join hr.appraisal a on a.tenant_id = e.tenant_id and a.employment_id = e.id
                        where e.tenant_id = :t and a.cycle_id = :c and pa.org_unit_id = :ou
                          and a.status = 'DRAFT' and a.goals_status in ('DRAFT','RETURNED')
                          and not exists (select 1 from hr.kpi_goal x where x.tenant_id = a.tenant_id
                                           and x.appraisal_id = a.id and x.parent_goal_id = :g
                                           and x.status = 'ACTIVE')""")
                .param("t", tenant()).param("asOf", asOf).param("c", cycleId).param("ou", g.orgUnitId())
                .param("g", goalId).query(UUID.class).list();
        for (UUID a : targets) {
            insertGoal(cycleId, a, "INDIVIDUAL", null, new GoalInput("INDIVIDUAL", null, goalId, g.kpiId(),
                    "KPI".equals(g.goalKind()) ? "KPI" : "OBJECTIVE", g.title(), g.description(), g.unit(),
                    g.targetValue(), weight, g.sortOrder()), "KPI".equals(g.goalKind()) ? "KPI" : "OBJECTIVE");
        }
        return targets.size();
    }

    // ================================================================================================ calibration

    @HrTransactional(readOnly = true)
    public Distribution distribution(UUID cycleId) {
        CycleView c = records.cycle(cycleId);
        AppraisalForm form = config.template(c.templateId()).form();
        List<String> ratings = db.jdbc().sql("""
                        select coalesce(rating_code, proposed_rating_code) from hr.appraisal
                         where tenant_id = :t and cycle_id = :c and status in ('CALIBRATION','FINALISED')""")
                .param("t", tenant()).param("c", cycleId).query(String.class).list();
        Map<String, Integer> counts = new LinkedHashMap<>();
        form.ratingScale().forEach(b -> counts.put(b.code(), 0));
        ratings.stream().filter(Objects::nonNull).forEach(r -> counts.merge(r, 1, Integer::sum));
        return new Distribution(cycleId, ratings.size(), counts, form.deviations(
                ratings.stream().filter(Objects::nonNull).toList(), GUIDE_TOLERANCE));
    }

    @HrTransactional
    public SessionView openSession(UUID cycleId, SessionInput in) {
        CycleView c = records.cycle(cycleId);
        if (!CyclePhase.CALIBRATION.name().equals(c.phase())) {
            throw ApiException.conflict("invalid-phase", "Calibration sessions are held in the calibration phase");
        }
        String name = AppraisalConfigService.trim(in.name());
        if (name == null) {
            throw ApiException.unprocessable("required", "The session name is required");
        }
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into hr.appraisal_calibration_session (tenant_id, id, cycle_id, name, org_unit_id,
                               session_date, participants, notes, created_by)
                        values (:t, :id, :c, :n, :ou, :d, :p, :notes, :actor)""")
                .param("t", tenant()).param("id", id).param("c", cycleId).param("n", name)
                .param("ou", in.orgUnitId()).param("d", in.sessionDate() == null ? clock.today() : in.sessionDate())
                .param("p", AppraisalConfigService.trim(in.participants()))
                .param("notes", AppraisalConfigService.trim(in.notes())).param("actor", actor()).update();
        return session(id);
    }

    @HrTransactional(readOnly = true)
    public List<SessionView> sessions(UUID cycleId) {
        return db.jdbc().sql("""
                        select * from hr.appraisal_calibration_session where tenant_id = :t and cycle_id = :c
                         order by session_date, created_at""")
                .param("t", tenant()).param("c", cycleId).query((rs, n) -> new SessionView(
                        rs.getObject("id", UUID.class), rs.getObject("cycle_id", UUID.class), rs.getString("name"),
                        rs.getObject("org_unit_id", UUID.class), rs.getObject("session_date", LocalDate.class),
                        rs.getString("participants"), rs.getString("notes"), rs.getString("status"))).list();
    }

    @HrTransactional
    public SessionView closeSession(UUID sessionId, String notes) {
        SessionView s = session(sessionId);
        db.jdbc().sql("""
                        update hr.appraisal_calibration_session set status = 'CLOSED', closed_at = now(),
                               notes = coalesce(:n, notes), updated_by = :actor, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("n", AppraisalConfigService.trim(notes)).param("actor", actor()).param("t", tenant())
                .param("id", sessionId).update();
        return session(s.id());
    }

    private SessionView session(UUID id) {
        return db.jdbc().sql("select * from hr.appraisal_calibration_session where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", id).query((rs, n) -> new SessionView(
                        rs.getObject("id", UUID.class), rs.getObject("cycle_id", UUID.class), rs.getString("name"),
                        rs.getObject("org_unit_id", UUID.class), rs.getObject("session_date", LocalDate.class),
                        rs.getString("participants"), rs.getString("notes"), rs.getString("status"))).optional()
                .orElseThrow(() -> ApiException.notFound("Calibration session", id));
    }

    /**
     * Calibrates the rating (and optionally the score) of one appraisal in the calibration phase (BR-PPL-092); a
     * rating different from the manager's proposal needs a reason. The distribution guide is a warning, returned by
     * {@link #distribution}.
     */
    @HrTransactional
    public AppraisalView calibrate(UUID appraisalId, CalibrateInput in) {
        AppraisalView a = records.appraisal(appraisalId);
        access.require(PeoplePermissions.APPRAISAL_CALIBRATE, a.employmentId(), clock.today());
        checkVersion(a.version(), in.version());
        if (!"CALIBRATION".equals(a.status())) {
            throw ApiException.conflict("invalid-status", "Only an appraisal in calibration can be calibrated");
        }
        AppraisalForm form = config.template(a.templateId()).form();
        if (in.ratingCode() == null || !form.hasRating(in.ratingCode())) {
            throw ApiException.unprocessable("invalid-rating", "Unknown rating " + in.ratingCode());
        }
        if (in.score() != null) {
            try {
                form.checkScore(in.score());
            } catch (IllegalArgumentException e) {
                throw ApiException.unprocessable("invalid-score", e.getMessage());
            }
        }
        String reason = AppraisalConfigService.trim(in.reason());
        if (!in.ratingCode().equals(a.proposedRatingCode()) && reason == null) {
            throw ApiException.unprocessable("calibration-reason-required",
                    "Changing the manager's rating needs a reason");
        }
        if (in.sessionId() != null) {
            SessionView s = session(in.sessionId());
            if (!s.cycleId().equals(a.cycleId()) || !"OPEN".equals(s.status())) {
                throw ApiException.unprocessable("invalid-session", "Use an open session of the same cycle");
            }
        }
        db.jdbc().sql("""
                        update hr.appraisal set rating_code = :r, score = :s, calibration_reason = :reason,
                               calibration_session_id = :sess, calibrated_by = :actor, calibrated_at = now(),
                               updated_by = :actor, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("r", in.ratingCode()).param("s", in.score() != null ? in.score() : a.managerScore())
                .param("reason", reason).param("sess", in.sessionId()).param("actor", actor()).param("t", tenant())
                .param("id", appraisalId).update();
        return records.appraisal(appraisalId);
    }

    // ================================================================================================ finalise

    /**
     * Locks the final rating of every appraisal in calibration (calibrated rating, else the manager's proposal) and
     * publishes {@code people.AppraisalFinalised} per appraisal (BR-PPL-093) in the same transaction; open
     * calibration sessions close. Phase → CLOSED. The response carries the guide deviations as a warning.
     */
    @HrTransactional
    public Finalised finalise(UUID cycleId, int version) {
        CycleView c = records.cycle(cycleId);
        checkVersion(c.version(), version);
        if (!CyclePhase.CALIBRATION.name().equals(c.phase())) {
            throw ApiException.conflict("invalid-phase", "A cycle is finalised from the calibration phase");
        }
        long open = db.jdbc().sql("""
                        select count(*) from hr.appraisal where tenant_id = :t and cycle_id = :c
                           and status in ('DRAFT','SELF_REVIEW','MANAGER_REVIEW')""")
                .param("t", tenant()).param("c", cycleId).query(Long.class).single();
        if (open > 0) {
            throw ApiException.unprocessable("appraisals-open", open + " appraisal(s) are not in calibration");
        }
        TemplateView t = config.template(c.templateId());
        db.jdbc().sql("""
                        update hr.appraisal set status = 'FINALISED', rating_code = coalesce(rating_code,
                               proposed_rating_code), score = coalesce(score, manager_score), finalised_at = now(),
                               finalised_by = :actor, updated_by = :actor, version = version + 1
                         where tenant_id = :t and cycle_id = :c and status = 'CALIBRATION'""")
                .param("actor", actor()).param("t", tenant()).param("c", cycleId).update();
        db.jdbc().sql("""
                        update hr.appraisal_calibration_session set status = 'CLOSED', closed_at = now(),
                               updated_by = :actor, version = version + 1
                         where tenant_id = :t and cycle_id = :c and status = 'OPEN'""")
                .param("actor", actor()).param("t", tenant()).param("c", cycleId).update();
        int n = 0;
        for (AppraisalView a : records.appraisalsOfCycle(cycleId)) {
            if ("FINALISED".equals(a.status())) {
                publish(a, t);
                n++;
            }
        }
        setPhase(cycleId, CyclePhase.CLOSED, "finalised_at = now(), ");
        db.jdbc().sql("update hr.appraisal_cycle set finalised_by = :actor where tenant_id = :t and id = :id")
                .param("actor", actor()).param("t", tenant()).param("id", cycleId).update();
        List<Deviation> dev = distribution(cycleId).deviations();
        return new Finalised(records.cycle(cycleId), n, dev);
    }

    void publish(AppraisalView a, TemplateView t) {
        outbox.publish(new AppraisalFinalised(tenant(), a.legalEntityId(), a.personId(), a.employmentId(),
                a.periodEnd(), a.id(), a.cycleId(), a.cycleCode(), a.appraisalType(), a.periodStart(), a.periodEnd(),
                a.score(), t.scoreMax(), a.ratingCode(), a.recommendation()));
    }

    // ================================================================================================ helpers

    static void checkVersion(int current, Integer given) {
        if (given == null || given != current) {
            throw ApiException.conflict("stale-version", "The record was changed by someone else; reload it");
        }
    }

    private static List<UUID> uuids(Object o) {
        List<UUID> out = new ArrayList<>();
        if (o instanceof List<?> l) {
            for (Object x : l) {
                try {
                    out.add(UUID.fromString(String.valueOf(x)));
                } catch (IllegalArgumentException e) {
                    throw ApiException.unprocessable("invalid-population", "Invalid id in the population: " + x);
                }
            }
        }
        return out;
    }

    private static UUID tenant() {
        return AppraisalConfigService.tenant();
    }

    private static UUID actor() {
        return AppraisalConfigService.actor();
    }
}
