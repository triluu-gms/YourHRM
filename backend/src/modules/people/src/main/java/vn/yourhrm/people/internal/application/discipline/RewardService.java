package vn.yourhrm.people.internal.application.discipline;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.api.RewardApproved;
import vn.yourhrm.people.internal.application.DecisionService;
import vn.yourhrm.people.internal.application.DecisionService.Decision;
import vn.yourhrm.people.internal.application.DecisionService.Issue;
import vn.yourhrm.people.internal.application.EmployeeAccess;
import vn.yourhrm.people.internal.application.discipline.DisciplineSupport.Emp;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.HrOutbox;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.shared.auth.api.ScopePredicate.SqlFragment;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Rewards (BR-PPL-085): HR proposes (DRAFT), submits (REWARD decision pending + Core workflow {@code hr.REWARD}); on
 * approval {@code people.RewardApproved} gives Payroll the amount, pay month, tax flag and pay component (rewards are
 * Payroll variable input, R2-05). The amount is P2: shown only to callers with {@code hr.compensation.view} on the
 * employee (masked as null otherwise).
 */
@Service
public class RewardService {

    private static final Set<String> TYPES = Set.of("CASH", "CERTIFICATE", "TITLE", "IN_KIND");
    private static final Set<String> LEVELS = Set.of("COMPANY", "STATE", "OTHER");

    public record RewardView(UUID id, UUID employmentId, String employeeNo, String employeeName, String rewardType,
            String rewardLevel, String title, String reason, LocalDate rewardDate, BigDecimal amount,
            boolean amountMasked, String currencyCode, boolean taxable, LocalDate targetPayMonth,
            String componentCode, UUID decisionId, String decisionNo, String status, String cancelReason,
            int version) {
    }

    public record NewReward(UUID employmentId, String rewardType, String rewardLevel, String title, String reason,
            LocalDate rewardDate, BigDecimal amount, Boolean taxable, LocalDate targetPayMonth,
            String componentCode) {
    }

    public record SubmitRequest(String signatoryName, String signatoryTitle, Integer version) {
    }

    private final HrDb db;
    private final HrOutbox outbox;
    private final EmployeeAccess access;
    private final DisciplineSupport support;
    private final DecisionService decisions;
    private final BusinessClock clock;

    public RewardService(HrDb db, HrOutbox outbox, EmployeeAccess access, DisciplineSupport support,
            DecisionService decisions, BusinessClock clock) {
        this.db = db;
        this.outbox = outbox;
        this.access = access;
        this.support = support;
        this.decisions = decisions;
        this.clock = clock;
    }

    @HrTransactional
    public RewardView create(NewReward n) {
        access.require(PeoplePermissions.REWARD_UPDATE, n.employmentId(), clock.today());
        Emp e = support.employment(n.employmentId());
        String type = upper(n.rewardType());
        if (!TYPES.contains(type)) {
            throw new IllegalArgumentException("Reward type: CASH, CERTIFICATE, TITLE or IN_KIND");
        }
        String level = n.rewardLevel() == null ? "COMPANY" : upper(n.rewardLevel());
        if (!LEVELS.contains(level)) {
            throw new IllegalArgumentException("Reward level: COMPANY, STATE or OTHER");
        }
        if (n.title() == null || n.title().isBlank()) {
            throw new IllegalArgumentException("A reward needs its title");
        }
        if ("CASH".equals(type)) {
            if (n.amount() == null || n.amount().signum() <= 0) {
                throw new IllegalArgumentException("A cash reward needs a positive amount");
            }
            if (n.targetPayMonth() == null) {
                throw new IllegalArgumentException("A cash reward needs the pay month Payroll pays it in");
            }
        } else if (n.amount() != null && n.amount().signum() <= 0) {
            throw new IllegalArgumentException("The amount must be positive");
        }
        UUID id = db.jdbc().sql("""
                        insert into hr.reward (tenant_id, employment_id, legal_entity_id, reward_type, reward_level,
                               title, reason, reward_date, amount, is_taxable, target_pay_month, component_code,
                               status, created_by, updated_by)
                        values (:t, :e, :le, :ty, :lv, :ti, :r, :d, :a, :tax, :m, :c, 'DRAFT', :u, :u) returning id""")
                .param("t", DisciplineSupport.tenant()).param("e", e.id()).param("le", e.legalEntityId())
                .param("ty", type).param("lv", level).param("ti", n.title().strip())
                .param("r", DisciplineService.trim(n.reason()))
                .param("d", n.rewardDate() == null ? clock.today() : n.rewardDate()).param("a", n.amount())
                .param("tax", n.taxable() == null || n.taxable())
                .param("m", n.targetPayMonth() == null ? null : n.targetPayMonth().withDayOfMonth(1))
                .param("c", DisciplineService.trim(n.componentCode())).param("u", DisciplineSupport.actor())
                .query(UUID.class).single();
        return load(id);
    }

    @HrTransactional
    public RewardView submit(UUID id, SubmitRequest r) {
        RewardView v = actionable(id, r.version(), "DRAFT");
        Emp e = support.employment(v.employmentId());
        Decision d = decisions.issuePending(new Issue(e.legalEntityId(), "REWARD", e.id(), v.rewardDate(),
                r.signatoryName(), r.signatoryTitle(), null));
        db.jdbc().sql("""
                        update hr.reward set status = 'PENDING_APPROVAL', decision_id = :d, updated_by = :u,
                               version = version + 1 where tenant_id = :t and id = :id""")
                .param("d", d.id()).param("u", DisciplineSupport.actor()).param("t", DisciplineSupport.tenant())
                .param("id", id).update();
        RewardView after = load(id);
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("rewardType", after.rewardType());
        summary.put("rewardLevel", after.rewardLevel());
        BigDecimal amount = rawAmount(id);
        if (amount != null) {
            summary.put("amount", amount);
        }
        if (after.targetPayMonth() != null) {
            summary.put("targetPayMonth", after.targetPayMonth().toString());
        }
        Map<String, Object> conditions = new LinkedHashMap<>();
        conditions.put("rewardType", after.rewardType());
        conditions.put("amount", amount == null ? BigDecimal.ZERO : amount);
        support.startApproval(DisciplineCatalogues.PROCESS_REWARD, DisciplineCatalogues.SUBJECT_REWARD, id,
                after.version(), e, summary, conditions, clock.today());
        return after;
    }

    @HrTransactional
    public Map<String, Object> applyOutcome(UUID id, String outcome, UUID workflowInstanceId) {
        Row row = row(id);
        if (!"PENDING_APPROVAL".equals(row.status())) {
            return Map.of("rewardStatus", row.status());
        }
        if (!"APPROVED".equals(outcome)) {
            Decision d = decisions.find(row.decisionId()).orElseThrow();
            decisions.cancel(d.id(), d.version());
            db.jdbc().sql("""
                            update hr.reward set status = 'DRAFT', decision_id = null, version = version + 1
                             where tenant_id = :t and id = :id""")
                    .param("t", DisciplineSupport.tenant()).param("id", id).update();
            return Map.of("rewardStatus", "DRAFT");
        }
        Decision d = decisions.approve(row.decisionId(), workflowInstanceId);
        db.jdbc().sql("""
                        update hr.reward set status = 'APPROVED', approved_at = now(), workflow_instance_id = :wf,
                               version = version + 1 where tenant_id = :t and id = :id""")
                .param("wf", workflowInstanceId).param("t", DisciplineSupport.tenant()).param("id", id).update();
        record Facts(String type, String level, BigDecimal amount, String currency, boolean taxable, LocalDate month,
                String component, LocalDate date) {
        }
        Facts f = db.jdbc().sql("""
                        select reward_type, reward_level, amount, currency_code, is_taxable, target_pay_month,
                               component_code, reward_date from hr.reward where tenant_id = :t and id = :id""")
                .param("t", DisciplineSupport.tenant()).param("id", id)
                .query((rs, n) -> new Facts(rs.getString(1), rs.getString(2), rs.getBigDecimal(3), rs.getString(4),
                        rs.getBoolean(5), DisciplineService.date(rs, 6), rs.getString(7),
                        DisciplineService.date(rs, 8))).single();
        Emp e = support.employment(row.employmentId());
        boolean payable = "CASH".equals(f.type()) && f.amount() != null;
        outbox.publish(new RewardApproved(DisciplineSupport.tenant(), e.legalEntityId(), e.personId(), e.id(),
                f.date(), id, d.id(), d.decisionNo(), f.type(), f.level(), f.amount(), f.currency(), f.taxable(),
                f.month(), f.component(), payable));
        return Map.of("rewardStatus", "APPROVED", "decisionNo", d.decisionNo());
    }

    @HrTransactional
    public RewardView cancel(UUID id, String reason, Integer version) {
        actionable(id, version, "DRAFT");
        db.jdbc().sql("""
                        update hr.reward set status = 'CANCELLED', cancel_reason = :r, updated_by = :u,
                               version = version + 1 where tenant_id = :t and id = :id""")
                .param("r", DisciplineService.trim(reason)).param("u", DisciplineSupport.actor())
                .param("t", DisciplineSupport.tenant()).param("id", id).update();
        return load(id);
    }

    @HrTransactional(readOnly = true)
    public List<RewardView> forEmployment(UUID employmentId) {
        access.require(PeoplePermissions.REWARD_VIEW, employmentId, clock.today());
        return db.jdbc().sql("""
                        select id from hr.reward where tenant_id = :t and employment_id = :e
                         order by reward_date desc nulls last, created_at desc""")
                .param("t", DisciplineSupport.tenant()).param("e", employmentId).query(UUID.class).list()
                .stream().map(this::load).toList();
    }

    /** Rewards in the caller's scope (optionally of one status / pay month). */
    @HrTransactional(readOnly = true)
    public List<RewardView> list(String status, LocalDate payMonth) {
        LocalDate today = clock.today();
        SqlFragment scope = access.scope(PeoplePermissions.REWARD_VIEW, today, "sc");
        return db.jdbc().sql("""
                        select r.id
                          from""" + " " + EmployeeAccess.EMPLOYMENT_SCOPE_JOIN + """
                          join hr.reward r on r.tenant_id = e.tenant_id and r.employment_id = e.id
                         where e.tenant_id = :t and (""" + scope.sql() + """
                           ) and (cast(:st as text) is null or r.status = :st)
                           and (cast(:pm as date) is null or r.target_pay_month = :pm)
                         order by r.created_at desc limit 500""")
                .param("t", DisciplineSupport.tenant()).param("asOf", today).param("st", status)
                .param("pm", payMonth == null ? null : payMonth.withDayOfMonth(1)).params(scope.params())
                .query(UUID.class).list().stream().map(this::load).toList();
    }

    // ============================================================================================== internals

    private record Row(UUID employmentId, UUID decisionId, String status, int version) {
    }

    private Row row(UUID id) {
        return db.jdbc().sql("select employment_id, decision_id, status, version from hr.reward "
                        + "where tenant_id = :t and id = :id")
                .param("t", DisciplineSupport.tenant()).param("id", id)
                .query((rs, n) -> new Row(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                        rs.getInt(4)))
                .optional().orElseThrow(() -> ApiException.notFound("Reward", id));
    }

    private BigDecimal rawAmount(UUID id) {
        return db.jdbc().sql("select amount from hr.reward where tenant_id = :t and id = :id")
                .param("t", DisciplineSupport.tenant()).param("id", id).query(BigDecimal.class).optional()
                .orElse(null);
    }

    private RewardView actionable(UUID id, Integer version, String... statuses) {
        Row r = row(id);
        if (!access.can(PeoplePermissions.REWARD_UPDATE, r.employmentId(), clock.today())) {
            throw ApiException.notFound("Reward", id);
        }
        DisciplineSupport.checkVersion(r.version(), version);
        if (!List.of(statuses).contains(r.status())) {
            throw ApiException.conflict("invalid-status-transition", "The reward is " + r.status());
        }
        return load(id);
    }

    private RewardView load(UUID id) {
        LocalDate today = clock.today();
        return db.jdbc().sql("""
                        select r.id, r.employment_id, e.employee_no, p.full_name, r.reward_type, r.reward_level,
                               r.title, r.reason, r.reward_date, r.amount, r.currency_code, r.is_taxable,
                               r.target_pay_month, r.component_code, r.decision_id, d.decision_no, r.status,
                               r.cancel_reason, r.version
                          from hr.reward r
                          join hr.employment e on e.tenant_id = r.tenant_id and e.id = r.employment_id
                          join hr.person p on p.tenant_id = e.tenant_id and p.id = e.person_id
                          left join hr.decision d on d.tenant_id = r.tenant_id and d.id = r.decision_id
                         where r.tenant_id = :t and r.id = :id""")
                .param("t", DisciplineSupport.tenant()).param("id", id)
                .query((rs, n) -> {
                    UUID emp = rs.getObject(2, UUID.class);
                    BigDecimal amount = rs.getBigDecimal(10);
                    boolean masked = amount != null
                            && !access.can(PeoplePermissions.COMPENSATION_VIEW, emp, today);
                    return new RewardView(rs.getObject(1, UUID.class), emp, rs.getString(3), rs.getString(4),
                            rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8),
                            DisciplineService.date(rs, 9), masked ? null : amount, masked, rs.getString(11),
                            rs.getBoolean(12), DisciplineService.date(rs, 13), rs.getString(14),
                            rs.getObject(15, UUID.class), rs.getString(16), rs.getString(17), rs.getString(18),
                            rs.getInt(19));
                })
                .optional().orElseThrow(() -> ApiException.notFound("Reward", id));
    }

    private static String upper(String s) {
        return s == null ? "" : s.strip().toUpperCase(Locale.ROOT);
    }
}
