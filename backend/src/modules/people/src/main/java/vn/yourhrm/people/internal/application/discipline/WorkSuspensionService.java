package vn.yourhrm.people.internal.application.discipline;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.api.WorkSuspensionChanged;
import vn.yourhrm.people.internal.application.DecisionService;
import vn.yourhrm.people.internal.application.DecisionService.Decision;
import vn.yourhrm.people.internal.application.DecisionService.Issue;
import vn.yourhrm.people.internal.application.EmployeeAccess;
import vn.yourhrm.people.internal.application.discipline.DisciplineSupport.Emp;
import vn.yourhrm.people.internal.domain.discipline.DisciplineRules;
import vn.yourhrm.people.internal.domain.discipline.DisciplineRules.Params;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.HrOutbox;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Suspension of work during a discipline investigation (BR-PPL-082, Labour Code art. 128 [verify-legal]): at most
 * {@code max_days.STANDARD} days ({@code max_days.SPECIAL} in a special case with its reason), the salary advance
 * percent from the legal parameter, a numbered WORK_SUSPENSION decision issued by HR (the investigation is urgent: no
 * workflow), {@code people.WorkSuspensionChanged} to Payroll / T&A. Ending it records the outcome: NOT_DISCIPLINED gives
 * the full salary back for the period. Not the contract suspension (tạm hoãn HĐLĐ, BR-PPL-056).
 */
@Service
public class WorkSuspensionService {

    private static final Set<String> OUTCOMES = Set.of("NOT_DISCIPLINED", "DISCIPLINED", "DISMISSED");
    private static final Set<String> STATUSES = Set.of("ACTIVE", "ENDED", "CANCELLED");

    public record SuspensionView(UUID id, UUID employmentId, String employeeNo, String employeeName, UUID caseId, LocalDate fromDate, LocalDate toDate,
            long days, boolean specialCase, String specialReason, BigDecimal advancePct, String reason,
            UUID decisionId, String decisionNo, String status, LocalDate endedOn, String outcome, String cancelReason,
            int version) {
    }

    public record NewSuspension(UUID employmentId, UUID caseId, LocalDate fromDate, LocalDate toDate,
            Boolean specialCase, String specialReason, String reason, String signatoryName, String signatoryTitle) {
    }

    private final HrDb db;
    private final HrOutbox outbox;
    private final EmployeeAccess access;
    private final DisciplineSupport support;
    private final DecisionService decisions;
    private final BusinessClock clock;

    public WorkSuspensionService(HrDb db, HrOutbox outbox, EmployeeAccess access, DisciplineSupport support,
            DecisionService decisions, BusinessClock clock) {
        this.db = db;
        this.outbox = outbox;
        this.access = access;
        this.support = support;
        this.decisions = decisions;
        this.clock = clock;
    }

    @HrTransactional
    public SuspensionView create(NewSuspension s) {
        access.require(PeoplePermissions.DISCIPLINE_UPDATE, s.employmentId(), clock.today());
        Emp e = support.employment(s.employmentId());
        if (!"ACTIVE".equals(e.status())) {
            throw ApiException.conflict("employment-not-active", "The employment is " + e.status());
        }
        if (s.fromDate() == null || s.toDate() == null || s.toDate().isBefore(s.fromDate())) {
            throw new IllegalArgumentException("A suspension needs its from and to dates");
        }
        if (s.reason() == null || s.reason().isBlank()) {
            throw new IllegalArgumentException("A suspension needs its reason (the violation investigated)");
        }
        boolean special = Boolean.TRUE.equals(s.specialCase());
        if (special && (s.specialReason() == null || s.specialReason().isBlank())) {
            throw new IllegalArgumentException("A special-case suspension needs its reason");
        }
        if (s.caseId() != null) {
            Integer n = db.jdbc().sql("""
                            select count(*) from hr.discipline_case where tenant_id = :t and id = :c
                               and employment_id = :e""")
                    .param("t", DisciplineSupport.tenant()).param("c", s.caseId()).param("e", e.id())
                    .query(Integer.class).single();
            if (n == 0) {
                throw new IllegalArgumentException("The discipline case belongs to another employee");
            }
        }
        Params p = support.params(e.legalEntityId(), s.fromDate());
        long days = DisciplineRules.suspensionDays(s.fromDate(), s.toDate());
        int max = DisciplineRules.maxSuspensionDays(p, special);
        if (days > max) {
            throw ApiException.unprocessable("suspension-too-long", "A suspension lasts at most " + max
                    + " days" + (special ? "" : " (or longer in a special case)") + " (art. 128)");
        }
        Decision d = decisions.issue(new Issue(e.legalEntityId(), "WORK_SUSPENSION", e.id(), s.fromDate(),
                s.signatoryName(), s.signatoryTitle(), null));
        UUID id;
        try {
            id = db.jdbc().sql("""
                            insert into hr.work_suspension (tenant_id, employment_id, legal_entity_id, case_id, from_date,
                                   to_date, special_case, special_reason, advance_pct, reason, decision_id, status,
                                   created_by, updated_by)
                            values (:t, :e, :le, :c, :f, :to, :sp, :spr, :pct, :r, :d, 'ACTIVE', :u, :u)
                            returning id""")
                    .param("t", DisciplineSupport.tenant()).param("e", e.id()).param("le", e.legalEntityId())
                    .param("c", s.caseId()).param("f", s.fromDate()).param("to", s.toDate()).param("sp", special)
                    .param("spr", DisciplineService.trim(s.specialReason())).param("pct", p.advancePct())
                    .param("r", s.reason().strip()).param("d", d.id()).param("u", DisciplineSupport.actor())
                    .query(UUID.class).single();
        } catch (org.springframework.dao.DataIntegrityViolationException ex) {
            throw ApiException.conflict("suspension-overlap", "The employee is already suspended in that period");
        }
        publish(id);
        return load(id);
    }

    @HrTransactional
    public SuspensionView end(UUID id, LocalDate endedOn, String outcome, Integer version) {
        SuspensionView v = actionable(id, version);
        String o = outcome == null ? "" : outcome.toUpperCase(Locale.ROOT);
        if (!OUTCOMES.contains(o)) {
            throw new IllegalArgumentException("Outcome: NOT_DISCIPLINED, DISCIPLINED or DISMISSED");
        }
        LocalDate on = endedOn == null ? clock.today() : endedOn;
        if (on.isBefore(v.fromDate())) {
            throw new IllegalArgumentException("A suspension cannot end before it starts");
        }
        db.jdbc().sql("""
                        update hr.work_suspension set status = 'ENDED', ended_on = :on, outcome = :o,
                               to_date = least(to_date, :on), updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("on", on).param("o", o).param("u", DisciplineSupport.actor())
                .param("t", DisciplineSupport.tenant()).param("id", id).update();
        publish(id);
        return load(id);
    }

    @HrTransactional
    public SuspensionView cancel(UUID id, String reason, Integer version) {
        actionable(id, version);
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("A cancellation needs a reason");
        }
        if (reason.strip().length() > 2000) {
            throw new IllegalArgumentException("The reason is at most 2000 characters");
        }
        db.jdbc().sql("""
                        update hr.work_suspension set status = 'CANCELLED', cancel_reason = :r, updated_by = :u,
                               version = version + 1 where tenant_id = :t and id = :id""")
                .param("r", reason.strip()).param("u", DisciplineSupport.actor()).param("t", DisciplineSupport.tenant()).param("id", id)
                .update();
        publish(id);
        return load(id);
    }

    @HrTransactional(readOnly = true)
    public List<SuspensionView> forEmployment(UUID employmentId) {
        access.require(PeoplePermissions.DISCIPLINE_VIEW, employmentId, clock.today());
        return db.jdbc().sql("""
                        select id from hr.work_suspension where tenant_id = :t and employment_id = :e
                         order by from_date desc""")
                .param("t", DisciplineSupport.tenant()).param("e", employmentId).query(UUID.class).list()
                .stream().map(this::load).toList();
    }

    /**
     * Tenant-wide list (P2C Dev8, gap 1): the work suspensions of the employees in the caller's
     * {@code hr.discipline.view} scope, filtered and paged, newest first ({@code from} / {@code to} bound the start).
     */
    @HrTransactional(readOnly = true)
    public DisciplineSupport.Page<SuspensionView> list(DisciplineSupport.ListFilter f) {
        DisciplineSupport.Page<UUID> ids = support.scopedPage("hr.work_suspension", "from_date",
                PeoplePermissions.DISCIPLINE_VIEW, STATUSES, f, access, clock.today());
        return new DisciplineSupport.Page<>(ids.items().stream().map(this::load).toList(), ids.total(), ids.page(),
                ids.size());
    }

    private SuspensionView actionable(UUID id, Integer version) {
        SuspensionView v = load(id);
        if (!access.can(PeoplePermissions.DISCIPLINE_UPDATE, v.employmentId(), clock.today())) {
            throw ApiException.notFound("Work suspension", id);
        }
        DisciplineSupport.checkVersion(v.version(), version);
        if (!"ACTIVE".equals(v.status())) {
            throw ApiException.conflict("invalid-status-transition", "The suspension is " + v.status());
        }
        return v;
    }

    private void publish(UUID id) {
        SuspensionView v = load(id);
        Emp e = support.employment(v.employmentId());
        outbox.publish(new WorkSuspensionChanged(DisciplineSupport.tenant(), e.legalEntityId(), e.personId(), e.id(),
                v.fromDate(), id, v.fromDate(), v.toDate(), v.advancePct(), v.status(), v.outcome(),
                "NOT_DISCIPLINED".equals(v.outcome()), v.decisionId()));
    }

    private SuspensionView load(UUID id) {
        return db.jdbc().sql("""
                        select s.id, s.employment_id, e.employee_no, p.full_name, s.case_id, s.from_date, s.to_date, s.special_case,
                               s.special_reason, s.advance_pct, s.reason, s.decision_id, d.decision_no, s.status,
                               s.ended_on, s.outcome, s.cancel_reason, s.version
                          from hr.work_suspension s
                          join hr.employment e on e.tenant_id = s.tenant_id and e.id = s.employment_id
                          join hr.person p on p.tenant_id = e.tenant_id and p.id = e.person_id
                          left join hr.decision d on d.tenant_id = s.tenant_id and d.id = s.decision_id
                         where s.tenant_id = :t and s.id = :id""")
                .param("t", DisciplineSupport.tenant()).param("id", id)
                .query((rs, n) -> {
                    LocalDate f = DisciplineService.date(rs, 6);
                    LocalDate to = DisciplineService.date(rs, 7);
                    return new SuspensionView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                            rs.getString(3), rs.getString(4), rs.getObject(5, UUID.class), f, to,
                            DisciplineRules.suspensionDays(f, to), rs.getBoolean(8), rs.getString(9),
                            rs.getBigDecimal(10), rs.getString(11), rs.getObject(12, UUID.class), rs.getString(13),
                            rs.getString(14), DisciplineService.date(rs, 15), rs.getString(16), rs.getString(17),
                            rs.getInt(18));
                })
                .optional().orElseThrow(() -> ApiException.notFound("Work suspension", id));
    }
}
