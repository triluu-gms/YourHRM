package vn.yourhrm.people.internal.application.rehire;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.api.SeniorityRecognised;
import vn.yourhrm.people.internal.application.EmployeeAccess;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.HrOutbox;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Dev1 ppl-p2, BR-PPL-005: rehire history and the seniority choice. The history lists every employment of the person in
 * the tenant (all legal entities) with the separation that ended it (reason, last working day, rehire eligibility).
 * For an employment that follows earlier ones HR chooses how seniority counts: from the new hire date (NEW), with the
 * service of earlier employments added (RECOGNISE_PRIOR) or from a date of its own (CUSTOM, with a reason).
 */
@Service
public class RehireService {

    public enum Mode { NEW, RECOGNISE_PRIOR, CUSTOM }

    public record Separation(String separationType, String reasonCode, LocalDate lastWorkingDate,
            LocalDate terminationDate, Boolean rehireEligible, String status) {
    }

    public record HistoryEntry(UUID employmentId, String employeeNo, UUID legalEntityId, String hireType,
            LocalDate hireDate, LocalDate endDate, LocalDate originalHireDate, LocalDate seniorityDate, String status,
            Boolean rehireEligible, UUID previousEmploymentId, Separation separation) {
    }

    public record History(UUID personId, boolean rehireEligible, List<HistoryEntry> employments) {
    }

    public record Choice(Mode mode, LocalDate seniorityDate, List<UUID> previousEmploymentIds, String reason) {
    }

    public record SeniorityView(UUID employmentId, LocalDate hireDate, LocalDate originalHireDate,
            LocalDate seniorityDate, String mode, int recognisedDays, List<UUID> previousEmploymentIds) {
    }

    private record Emp(UUID id, UUID personId, UUID legalEntityId, LocalDate hireDate, LocalDate endDate,
            String status, LocalDate originalHireDate) {
    }

    private final HrDb db;
    private final EmployeeAccess access;
    private final HrOutbox outbox;
    private final AuditLog audit;
    private final BusinessClock clock;

    public RehireService(HrDb db, EmployeeAccess access, HrOutbox outbox, AuditLog audit, BusinessClock clock) {
        this.db = db;
        this.access = access;
        this.outbox = outbox;
        this.audit = audit;
        this.clock = clock;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    /**
     * Employments of the person the caller may see, oldest first. {@code rehireEligible} is false when any ended
     * employment (or its separation) was marked not eligible for rehire.
     */
    @HrTransactional(readOnly = true)
    public History history(UUID personId) {
        LocalDate today = clock.today();
        access.requirePerson(PeoplePermissions.EMPLOYEE_VIEW, personId, today);
        List<HistoryEntry> all = db.jdbc().sql("""
                        select e.id, e.employee_no, e.legal_entity_id, e.hire_type, e.hire_date, e.end_date,
                               e.original_hire_date, e.seniority_date, e.status, e.is_rehire_eligible,
                               e.previous_employment_id, s.separation_type, s.reason_code, s.last_working_date,
                               s.termination_date, s.is_rehire_eligible as s_rehire, s.status as s_status
                          from hr.employment e
                          left join lateral (
                                select * from hr.separation x
                                 where x.tenant_id = e.tenant_id and x.employment_id = e.id
                                   and x.status not in ('WITHDRAWN', 'CANCELLED', 'REJECTED')
                                 order by x.created_at desc limit 1) s on true
                         where e.tenant_id = :t and e.person_id = :p and e.status <> 'CANCELLED'
                         order by e.hire_date, e.id""")
                .param("t", tenant()).param("p", personId)
                .query((rs, n) -> new HistoryEntry(rs.getObject("id", UUID.class), rs.getString("employee_no"),
                        rs.getObject("legal_entity_id", UUID.class), rs.getString("hire_type"),
                        rs.getObject("hire_date", LocalDate.class), rs.getObject("end_date", LocalDate.class),
                        rs.getObject("original_hire_date", LocalDate.class),
                        rs.getObject("seniority_date", LocalDate.class), rs.getString("status"),
                        (Boolean) rs.getObject("is_rehire_eligible"), rs.getObject("previous_employment_id", UUID.class),
                        rs.getString("s_status") == null ? null
                                : new Separation(rs.getString("separation_type"), rs.getString("reason_code"),
                                        rs.getObject("last_working_date", LocalDate.class),
                                        rs.getObject("termination_date", LocalDate.class),
                                        (Boolean) rs.getObject("s_rehire"), rs.getString("s_status"))))
                .list();
        boolean eligible = all.stream().noneMatch(h -> Boolean.FALSE.equals(h.rehireEligible())
                || (h.separation() != null && Boolean.FALSE.equals(h.separation().rehireEligible())));
        List<HistoryEntry> visible = all.stream()
                .filter(h -> access.can(PeoplePermissions.EMPLOYEE_VIEW, h.employmentId(), today)).toList();
        return new History(personId, eligible, visible);
    }

    @HrTransactional(readOnly = true)
    public SeniorityView seniority(UUID employmentId) {
        access.require(PeoplePermissions.EMPLOYEE_VIEW, employmentId, clock.today());
        Emp e = employment(employmentId);
        LocalDate seniority = db.jdbc().sql("select seniority_date from hr.employment where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", employmentId).query(LocalDate.class).single();
        return new SeniorityView(e.id(), e.hireDate(), e.originalHireDate(), seniority, null,
                seniority == null ? 0 : (int) Math.max(0, ChronoUnit.DAYS.between(seniority, e.hireDate())), List.of());
    }

    /** Sets the seniority date of an employment that follows earlier employments of the same person. */
    @HrTransactional
    public SeniorityView choose(UUID employmentId, Choice c) {
        access.require(PeoplePermissions.EMPLOYMENT_UPDATE, employmentId, clock.today());
        if (c.mode() == null || c.reason() == null || c.reason().isBlank()) {
            throw ApiException.unprocessable("invalid-seniority-choice", "mode and reason are required");
        }
        Emp e = employment(employmentId);
        if ("CANCELLED".equals(e.status()) || "TERMINATED".equals(e.status())) {
            throw ApiException.conflict("employment-not-live", "The employment is " + e.status());
        }
        List<Emp> prior = db.jdbc().sql("""
                        select id, person_id, legal_entity_id, hire_date, end_date, status, original_hire_date
                          from hr.employment
                         where tenant_id = :t and person_id = :p and id <> :id and status = 'TERMINATED'
                           and end_date < :hire
                         order by hire_date""")
                .param("t", tenant()).param("p", e.personId()).param("id", employmentId).param("hire", e.hireDate())
                .query((rs, n) -> new Emp(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getObject(4, LocalDate.class), rs.getObject(5, LocalDate.class),
                        rs.getString(6), rs.getObject(7, LocalDate.class)))
                .list();
        if (prior.isEmpty()) {
            throw ApiException.unprocessable("no-prior-employment",
                    "The person has no earlier employment that ended before this hire");
        }
        LocalDate original = prior.getFirst().originalHireDate() != null
                && prior.getFirst().originalHireDate().isBefore(prior.getFirst().hireDate())
                ? prior.getFirst().originalHireDate() : prior.getFirst().hireDate();
        List<UUID> counted = new ArrayList<>();
        int days = 0;
        LocalDate seniority;
        switch (c.mode()) {
            case NEW -> seniority = e.hireDate();
            case RECOGNISE_PRIOR -> {
                Set<UUID> chosen = c.previousEmploymentIds() == null || c.previousEmploymentIds().isEmpty()
                        ? null : new LinkedHashSet<>(c.previousEmploymentIds());
                for (Emp p : prior) {
                    if (chosen == null || chosen.remove(p.id())) {
                        counted.add(p.id());
                        days += (int) ChronoUnit.DAYS.between(p.hireDate(), p.endDate()) + 1;
                    }
                }
                if (chosen != null && !chosen.isEmpty()) {
                    throw ApiException.unprocessable("not-a-prior-employment",
                            "Not an earlier, ended employment of this person: " + chosen);
                }
                seniority = e.hireDate().minusDays(days);
            }
            case CUSTOM -> {
                if (c.seniorityDate() == null || c.seniorityDate().isAfter(e.hireDate())
                        || c.seniorityDate().isBefore(original)) {
                    throw ApiException.unprocessable("invalid-seniority-date",
                            "The seniority date must lie between the first hire (" + original + ") and the hire date");
                }
                seniority = c.seniorityDate();
            }
            default -> throw new IllegalStateException();
        }
        UUID lastPrior = prior.getLast().id();
        db.jdbc().sql("""
                        update hr.employment set seniority_date = :s, original_hire_date = :o,
                               previous_employment_id = coalesce(previous_employment_id, :prev),
                               version = version + 1, updated_by = :u
                         where tenant_id = :t and id = :id""")
                .param("s", seniority).param("o", original).param("prev", lastPrior)
                .param("u", TenantContext.current().userAccountId()).param("t", tenant()).param("id", employmentId)
                .update();
        outbox.publish(new SeniorityRecognised(tenant(), e.legalEntityId(), e.personId(), employmentId, e.hireDate(),
                c.mode().name(), seniority, original, days, List.copyOf(counted)));
        audit.record(new BusinessAction("CHOOSE_SENIORITY", "hr", "employment", employmentId, e.legalEntityId(),
                Map.of("mode", c.mode().name(), "seniorityDate", seniority.toString(), "reason", c.reason().strip())));
        return new SeniorityView(employmentId, e.hireDate(), original, seniority, c.mode().name(), days, counted);
    }

    private Emp employment(UUID id) {
        return db.jdbc().sql("""
                        select id, person_id, legal_entity_id, hire_date, end_date, status, original_hire_date
                          from hr.employment where tenant_id = :t and id = :id""")
                .param("t", tenant()).param("id", id)
                .query((rs, n) -> new Emp(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getObject(4, LocalDate.class), rs.getObject(5, LocalDate.class),
                        rs.getString(6), rs.getObject(7, LocalDate.class)))
                .optional().orElseThrow(() -> ApiException.notFound("Employment", id));
    }
}
