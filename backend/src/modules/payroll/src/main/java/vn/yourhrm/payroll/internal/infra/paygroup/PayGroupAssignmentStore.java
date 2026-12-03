package vn.yourhrm.payroll.internal.infra.paygroup;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.domain.paygroup.AssignmentPlanner.Span;
import vn.yourhrm.payroll.internal.domain.paygroup.PayGroupRule;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * SQL of {@code pay.pay_group_rule} and {@code pay.pay_group_assignment} (BR-PAY-085, US-PAY-021) and the employment
 * facts the rules read from {@code pay.employee_pay_profile}. Runs inside the caller's Payroll transaction; every
 * write is row-audited by the database (BR-PAY-121).
 */
@Component
public class PayGroupAssignmentStore {

    /** A stored assignment row ({@code validTo} exclusive). */
    public record AssignmentRow(UUID id, UUID employmentId, UUID payGroupId, String payGroupCode, UUID legalEntityId,
            LocalDate validFrom, LocalDate validTo, String source, UUID ruleId, String reasonCode, String status,
            int version) {

        public Span span() {
            return new Span(id, payGroupId, validFrom, validTo, source, ruleId, reasonCode);
        }
    }

    /** The facts of an employment the rules and the exception list read. */
    public record Employment(UUID employmentId, UUID personId, UUID legalEntityId, String employeeNo,
            String fullName, String status, LocalDate hireDate, LocalDate endDate, String workerCategoryCode,
            String employeeCategoryCode, UUID locationId) {
    }

    private final PayDb db;

    public PayGroupAssignmentStore(PayDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID actor() {
        return TenantContext.current().userAccountId();
    }

    // ============================================================================================ rules

    private static final String RULE_COLUMNS = """
            select id, pay_group_id, legal_entity_id, worker_category_code, employee_category_code, location_id,
                   priority, valid_from, valid_to, status, version
              from pay.pay_group_rule
            """;

    public record RuleRow(PayGroupRule rule, int version) {
    }

    public List<RuleRow> rules(UUID legalEntityId, UUID payGroupId) {
        return db.jdbc().sql(RULE_COLUMNS + """
                         where tenant_id = :t
                           and (cast(:le as uuid) is null or legal_entity_id = :le)
                           and (cast(:g as uuid) is null or pay_group_id = :g)
                         order by legal_entity_id, priority, valid_from""")
                .param("t", tenant()).param("le", legalEntityId).param("g", payGroupId)
                .query(PayGroupAssignmentStore::rule).list();
    }

    public Optional<RuleRow> rule(UUID id) {
        return db.jdbc().sql(RULE_COLUMNS + " where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", id).query(PayGroupAssignmentStore::rule).optional();
    }

    /** ACTIVE rules of the legal entity whose pay group is ACTIVE (what an evaluation may use). */
    public List<PayGroupRule> usableRules(UUID legalEntityId) {
        return db.jdbc().sql("""
                        select r.id, r.pay_group_id, r.legal_entity_id, r.worker_category_code,
                               r.employee_category_code, r.location_id, r.priority, r.valid_from, r.valid_to,
                               r.status, r.version
                          from pay.pay_group_rule r
                          join pay.pay_group g on g.tenant_id = r.tenant_id and g.id = r.pay_group_id
                         where r.tenant_id = :t and r.legal_entity_id = :le and r.status = 'ACTIVE'
                           and g.status = 'ACTIVE'
                        """)
                .param("t", tenant()).param("le", legalEntityId).query(PayGroupAssignmentStore::rule).list().stream()
                .map(RuleRow::rule).toList();
    }

    public UUID insertRule(PayGroupRule r) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into pay.pay_group_rule (tenant_id, id, pay_group_id, legal_entity_id,
                               worker_category_code, employee_category_code, location_id, priority, valid_from,
                               valid_to, status, created_by, updated_by)
                        values (:t, :id, :g, :le, :wc, :ec, :loc, :p, :f, :to, :st, :by, :by)
                        """)
                .param("t", tenant()).param("id", id).param("g", r.payGroupId()).param("le", r.legalEntityId())
                .param("wc", r.workerCategoryCode()).param("ec", r.employeeCategoryCode())
                .param("loc", r.locationId()).param("p", r.priority()).param("f", r.validFrom())
                .param("to", r.validTo()).param("st", r.status()).param("by", actor()).update();
        return id;
    }

    /** @return false when stale */
    public boolean updateRule(UUID id, PayGroupRule r, int version) {
        return db.jdbc().sql("""
                        update pay.pay_group_rule
                           set worker_category_code = :wc, employee_category_code = :ec, location_id = :loc,
                               priority = :p, valid_from = :f, valid_to = :to, status = :st, updated_at = now(),
                               updated_by = :by, version = version + 1
                         where tenant_id = :t and id = :id and version = :v
                        """)
                .param("wc", r.workerCategoryCode()).param("ec", r.employeeCategoryCode())
                .param("loc", r.locationId()).param("p", r.priority()).param("f", r.validFrom())
                .param("to", r.validTo()).param("st", r.status()).param("by", actor()).param("t", tenant())
                .param("id", id).param("v", version).update() == 1;
    }

    private static RuleRow rule(ResultSet rs, int n) throws SQLException {
        return new RuleRow(new PayGroupRule(rs.getObject("id", UUID.class), rs.getObject("pay_group_id", UUID.class),
                rs.getObject("legal_entity_id", UUID.class), rs.getString("worker_category_code"),
                rs.getString("employee_category_code"), rs.getObject("location_id", UUID.class),
                rs.getInt("priority"), rs.getObject("valid_from", LocalDate.class),
                rs.getObject("valid_to", LocalDate.class), rs.getString("status")), rs.getInt("version"));
    }

    // ============================================================================================ assignments

    private static final String ASSIGNMENT_COLUMNS = """
            select a.id, a.employment_id, a.pay_group_id, g.code as pay_group_code, a.legal_entity_id, a.valid_from,
                   a.valid_to, a.source, a.pay_group_rule_id, a.reason_code, a.status, a.version
              from pay.pay_group_assignment a
              join pay.pay_group g on g.tenant_id = a.tenant_id and g.id = a.pay_group_id
            """;

    /** Every row of the employment (cancelled ones when asked), oldest first. */
    public List<AssignmentRow> assignments(UUID employmentId, boolean withCancelled) {
        return db.jdbc().sql(ASSIGNMENT_COLUMNS + """
                         where a.tenant_id = :t and a.employment_id = :e and (:all or a.status = 'ACTIVE')
                         order by a.valid_from, a.created_at""")
                .param("t", tenant()).param("e", employmentId).param("all", withCancelled)
                .query(PayGroupAssignmentStore::assignment).list();
    }

    /** The ACTIVE rows of the employment, row-locked (serialises concurrent changes of one employment). */
    public List<AssignmentRow> lockActive(UUID employmentId) {
        return db.jdbc().sql("""
                        select a.id, a.employment_id, a.pay_group_id, g.code as pay_group_code, a.legal_entity_id,
                               a.valid_from, a.valid_to, a.source, a.pay_group_rule_id, a.reason_code, a.status,
                               a.version
                          from pay.pay_group_assignment a
                          join pay.pay_group g on g.tenant_id = a.tenant_id and g.id = a.pay_group_id
                         where a.tenant_id = :t and a.employment_id = :e and a.status = 'ACTIVE'
                         order by a.valid_from
                           for update of a""")
                .param("t", tenant()).param("e", employmentId).query(PayGroupAssignmentStore::assignment).list();
    }

    public Optional<AssignmentRow> assignment(UUID id) {
        return db.jdbc().sql(ASSIGNMENT_COLUMNS + " where a.tenant_id = :t and a.id = :id")
                .param("t", tenant()).param("id", id).query(PayGroupAssignmentStore::assignment).optional();
    }

    public UUID insert(UUID employmentId, UUID legalEntityId, Span s) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into pay.pay_group_assignment (tenant_id, id, employment_id, pay_group_id,
                               legal_entity_id, valid_from, valid_to, source, pay_group_rule_id, reason_code,
                               created_by, updated_by)
                        values (:t, :id, :e, :g, :le, :f, :to, :src, :rule, :reason, :by, :by)
                        """)
                .param("t", tenant()).param("id", id).param("e", employmentId).param("g", s.payGroupId())
                .param("le", legalEntityId).param("f", s.from()).param("to", s.to()).param("src", s.source())
                .param("rule", s.ruleId()).param("reason", s.reasonCode()).param("by", actor()).update();
        return id;
    }

    /** Every value of an ACTIVE row (dates, group, source, rule, reason). */
    public void update(UUID id, UUID legalEntityId, Span s) {
        db.jdbc().sql("""
                        update pay.pay_group_assignment
                           set pay_group_id = :g, legal_entity_id = :le, valid_from = :f, valid_to = :to,
                               source = :src, pay_group_rule_id = :rule, reason_code = :reason, updated_at = now(),
                               updated_by = :by, version = version + 1
                         where tenant_id = :t and id = :id and status = 'ACTIVE'
                        """)
                .param("g", s.payGroupId()).param("le", legalEntityId).param("f", s.from()).param("to", s.to())
                .param("src", s.source()).param("rule", s.ruleId()).param("reason", s.reasonCode())
                .param("by", actor()).param("t", tenant()).param("id", id).update();
    }

    public void cancel(UUID id) {
        db.jdbc().sql("""
                        update pay.pay_group_assignment
                           set status = 'CANCELLED', updated_at = now(), updated_by = :by, version = version + 1
                         where tenant_id = :t and id = :id and status = 'ACTIVE'
                        """)
                .param("by", actor()).param("t", tenant()).param("id", id).update();
    }

    private static AssignmentRow assignment(ResultSet rs, int n) throws SQLException {
        return new AssignmentRow(rs.getObject("id", UUID.class), rs.getObject("employment_id", UUID.class),
                rs.getObject("pay_group_id", UUID.class), rs.getString("pay_group_code"),
                rs.getObject("legal_entity_id", UUID.class), rs.getObject("valid_from", LocalDate.class),
                rs.getObject("valid_to", LocalDate.class), rs.getString("source"),
                rs.getObject("pay_group_rule_id", UUID.class), rs.getString("reason_code"), rs.getString("status"),
                rs.getInt("version"));
    }

    /**
     * Whether a frozen run (SUBMITTED, APPROVED, PAID, CLOSED) of one of {@code groups} covers a day of
     * [{@code from}, {@code to}) ({@code to} null = open): its results would no longer match the assignment.
     */
    public boolean frozenRunOverlaps(List<UUID> groups, LocalDate from, LocalDate to) {
        if (groups.isEmpty()) {
            return false;
        }
        return Boolean.TRUE.equals(db.jdbc().sql("""
                        select exists (
                          select 1 from pay.payroll_run r
                            join pay.pay_period p on p.tenant_id = r.tenant_id and p.id = r.pay_period_id
                           where r.tenant_id = :t and r.pay_group_id in (:g)
                             and r.status in ('SUBMITTED','APPROVED','PAID','CLOSED')
                             and p.period_end >= :f and (cast(:to as date) is null or p.period_start < :to))
                        """)
                .param("t", tenant()).param("g", groups).param("f", from).param("to", to)
                .query(Boolean.class).single());
    }

    /** The last day of the latest period of {@code groups} with a frozen run (SUBMITTED or later), if any. */
    public Optional<LocalDate> frozenThrough(List<UUID> groups) {
        if (groups.isEmpty()) {
            return Optional.empty();
        }
        return db.jdbc().sql("""
                        select p.period_end from pay.payroll_run r
                          join pay.pay_period p on p.tenant_id = r.tenant_id and p.id = r.pay_period_id
                         where r.tenant_id = :t and r.pay_group_id in (:g)
                           and r.status in ('SUBMITTED','APPROVED','PAID','CLOSED')
                         order by p.period_end desc
                         limit 1
                        """)
                .param("t", tenant()).param("g", groups).query(LocalDate.class).optional();
    }

    // ============================================================================================ employments

    private static final String EMPLOYMENT_COLUMNS = """
            select employment_id, person_id, legal_entity_id, employee_no, full_name, employment_status, hire_date,
                   end_date, worker_category_code, employee_category_code, location_id
              from pay.employee_pay_profile
            """;

    public Optional<Employment> employment(UUID employmentId) {
        return db.jdbc().sql(EMPLOYMENT_COLUMNS + " where tenant_id = :t and employment_id = :e")
                .param("t", tenant()).param("e", employmentId).query(PayGroupAssignmentStore::employment).optional();
    }

    /**
     * Employments of the legal entity employed on {@code asOf} (PRE_HIRE, ACTIVE or SUSPENDED, hired on or before
     * it, not ended before it) with no ACTIVE assignment covering it (BR-PAY-085 exception).
     */
    public List<Employment> unassigned(UUID legalEntityId, LocalDate asOf) {
        return db.jdbc().sql(EMPLOYMENT_COLUMNS + " p " + """
                         where p.tenant_id = :t and (cast(:le as uuid) is null or p.legal_entity_id = :le)
                           and p.employment_status in ('PRE_HIRE','ACTIVE','SUSPENDED')
                           and p.hire_date <= :d and (p.end_date is null or p.end_date >= :d)
                           and not exists (select 1 from pay.pay_group_assignment a
                                            where a.tenant_id = p.tenant_id and a.employment_id = p.employment_id
                                              and a.status = 'ACTIVE' and a.valid_during @> cast(:d as date))
                         order by p.legal_entity_id, p.employee_no""")
                .param("t", tenant()).param("le", legalEntityId).param("d", asOf)
                .query(PayGroupAssignmentStore::employment).list();
    }

    /** The placement facts the rules read (null keeps the stored value). */
    public void setPlacement(UUID employmentId, String employeeCategoryCode, UUID locationId) {
        db.jdbc().sql("""
                        update pay.employee_pay_profile
                           set employee_category_code = coalesce(:ec, employee_category_code),
                               location_id = coalesce(:loc, location_id), synced_at = now(), version = version + 1
                         where tenant_id = :t and employment_id = :e
                        """)
                .param("ec", employeeCategoryCode).param("loc", locationId).param("t", tenant())
                .param("e", employmentId).update();
    }

    private static Employment employment(ResultSet rs, int n) throws SQLException {
        return new Employment(rs.getObject("employment_id", UUID.class), rs.getObject("person_id", UUID.class),
                rs.getObject("legal_entity_id", UUID.class), rs.getString("employee_no"), rs.getString("full_name"),
                rs.getString("employment_status"), rs.getObject("hire_date", LocalDate.class),
                rs.getObject("end_date", LocalDate.class), rs.getString("worker_category_code"),
                rs.getString("employee_category_code"), rs.getObject("location_id", UUID.class));
    }
}
