package vn.yourhrm.people.internal.infra.assignment;

import java.time.LocalDate;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.shared.auth.api.spi.EmploymentAttributeMatcher;

/**
 * People's implementation of Core's custom-rule scope SPI (BR-CORE-032; P2C Dev1, P2C-INTEGRATE): the employments
 * (not cancelled) whose employee category on {@code asOf} — the ACTIVE {@code hr.employment_classification} row of
 * that day, else {@code hr.employment.employee_category_code} — is one of the codes, and that hold a current-knowledge
 * assignment line valid on {@code asOf} with one of the grades. Runs in a read-only People transaction on People's
 * pool, like {@link PeopleReportingLines}.
 */
@Component
@HrTransactional(readOnly = true)
public class PeopleEmploymentAttributeMatcher implements EmploymentAttributeMatcher {

    private final HrDb db;

    public PeopleEmploymentAttributeMatcher(HrDb db) {
        this.db = db;
    }

    @Override
    public Set<UUID> matching(UUID tenantId, Set<String> employeeCategoryCodes, Set<UUID> gradeIds, LocalDate asOf) {
        if (employeeCategoryCodes.isEmpty() && gradeIds.isEmpty()) {
            return Set.of();
        }
        boolean anyCategory = employeeCategoryCodes.isEmpty();
        boolean anyGrade = gradeIds.isEmpty();
        return new LinkedHashSet<>(db.jdbc().sql("""
                        select e.id from hr.employment e
                         where e.tenant_id = :t and e.status <> 'CANCELLED'
                           and (:anyCategory or coalesce(
                                 (select c.employee_category_code from hr.employment_classification c
                                   where c.tenant_id = e.tenant_id and c.employment_id = e.id and c.status = 'ACTIVE'
                                     and c.valid_during @> cast(:d as date)),
                                 e.employee_category_code) in (:codes))
                           and (:anyGrade or exists (
                                 select 1 from hr.assignment a
                                  where a.tenant_id = e.tenant_id and a.employment_id = e.id
                                    and a.superseded_at is null and a.valid_during @> cast(:d as date)
                                    and a.grade_id in (:grades)))""")
                .param("t", tenantId).param("d", asOf).param("anyCategory", anyCategory).param("anyGrade", anyGrade)
                .param("codes", anyCategory ? List.of("-") : List.copyOf(employeeCategoryCodes))
                .param("grades", anyGrade ? List.of(new UUID(0, 0)) : List.copyOf(gradeIds))
                .query(UUID.class).list());
    }
}
