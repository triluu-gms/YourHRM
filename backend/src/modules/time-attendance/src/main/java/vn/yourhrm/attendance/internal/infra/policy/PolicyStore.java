package vn.yourhrm.attendance.internal.infra.policy;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.attendance.internal.infra.AttDb;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * {@code att.policy_set} and {@code att.policy_assignment} (BR-ATT-083) and the resolution of the policy set of a kind
 * that applies to an employment on a date. Runs inside the caller's T&amp;A transaction.
 */
@Component
public class PolicyStore {

    public record SetRow(UUID id, String kind, String code, String nameVi, String nameEn, Map<String, Object> rules,
            String status, int version) {
    }

    public record AssignmentRow(UUID id, String kind, UUID policySetId, String policySetCode, String targetType,
            UUID legalEntityId, UUID orgUnitId, String employeeGroup, UUID employmentId, LocalDate validFrom,
            LocalDate validTo, String note, int version) {
    }

    public record NewAssignment(String kind, UUID policySetId, String targetType, UUID legalEntityId, UUID orgUnitId,
            String employeeGroup, UUID employmentId, LocalDate validFrom, LocalDate validTo, String note) {
    }

    /** Where an employment stands on a date: what the assignment targets are matched against. */
    public record Subject(UUID employmentId, UUID legalEntityId, UUID orgUnitId, String employeeGroup) {
    }

    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {
    };

    private final AttDb db;
    private final JsonMapper json;

    public PolicyStore(AttDb db, JsonMapper json) {
        this.db = db;
        this.json = json;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID actor() {
        return TenantContext.current().userAccountId();
    }

    // ================================================================================================= sets

    private static final String SET_COLUMNS = """
            select id, policy_kind, code, name_vi, name_en, rules::text, status, version from att.policy_set""";

    public UUID insertSet(String kind, String code, String nameVi, String nameEn, Map<String, Object> rules) {
        return db.jdbc().sql("""
                        insert into att.policy_set (tenant_id, policy_kind, code, name_vi, name_en, rules, created_by,
                               updated_by)
                        values (:t, :k, :c, :vi, :en, cast(:r as jsonb), :a, :a) returning id""")
                .param("t", tenant()).param("k", kind).param("c", code).param("vi", nameVi).param("en", nameEn)
                .param("r", json.writeValueAsString(rules)).param("a", actor()).query(UUID.class).single();
    }

    public boolean updateSet(UUID id, int version, String nameVi, String nameEn, Map<String, Object> rules,
            String status) {
        return db.jdbc().sql("""
                        update att.policy_set set name_vi = :vi, name_en = :en, rules = cast(:r as jsonb),
                               status = :s, updated_by = :a, version = version + 1
                         where tenant_id = :t and id = :id and version = :v""")
                .param("vi", nameVi).param("en", nameEn).param("r", json.writeValueAsString(rules))
                .param("s", status).param("a", actor()).param("t", tenant()).param("id", id).param("v", version)
                .update() == 1;
    }

    public Optional<SetRow> set(UUID id) {
        return db.jdbc().sql(SET_COLUMNS + " where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", id).query(this::mapSet).optional();
    }

    public Optional<SetRow> setByCode(String kind, String code) {
        return db.jdbc().sql(SET_COLUMNS + " where tenant_id = :t and policy_kind = :k and code = :c")
                .param("t", tenant()).param("k", kind).param("c", code).query(this::mapSet).optional();
    }

    public List<SetRow> sets(String kind) {
        return db.jdbc().sql(SET_COLUMNS + " where tenant_id = :t and (cast(:k as text) is null or policy_kind = :k)"
                        + " order by policy_kind, code")
                .param("t", tenant()).param("k", kind).query(this::mapSet).list();
    }

    private SetRow mapSet(ResultSet rs, int n) throws SQLException {
        return new SetRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getString(5), json.readValue(rs.getString(6), MAP), rs.getString(7), rs.getInt(8));
    }

    // ========================================================================================== assignments

    private static final String ASSIGNMENT_COLUMNS = """
            select a.id, a.policy_kind, a.policy_set_id, s.code, a.target_type, a.legal_entity_id, a.org_unit_id,
                   a.employee_group, a.employment_id, a.valid_from, a.valid_to, a.note, a.version
              from att.policy_assignment a
              join att.policy_set s on s.tenant_id = a.tenant_id and s.id = a.policy_set_id""";

    public UUID insertAssignment(NewAssignment a) {
        return db.jdbc().sql("""
                        insert into att.policy_assignment (tenant_id, policy_kind, policy_set_id, target_type,
                               legal_entity_id, org_unit_id, employee_group, employment_id, valid_from, valid_to,
                               note, created_by, updated_by)
                        values (:t, :k, :s, :tt, :le, :ou, :g, :emp, :f, :to, :note, :a, :a) returning id""")
                .param("t", tenant()).param("k", a.kind()).param("s", a.policySetId()).param("tt", a.targetType())
                .param("le", a.legalEntityId()).param("ou", a.orgUnitId()).param("g", a.employeeGroup())
                .param("emp", a.employmentId()).param("f", a.validFrom()).param("to", a.validTo())
                .param("note", a.note()).param("a", actor()).query(UUID.class).single();
    }

    /** Ends an assignment on {@code validTo} (exclusive). */
    public boolean endAssignment(UUID id, int version, LocalDate validTo) {
        return db.jdbc().sql("""
                        update att.policy_assignment set valid_to = :to, updated_by = :a, version = version + 1
                         where tenant_id = :t and id = :id and version = :v""")
                .param("to", validTo).param("a", actor()).param("t", tenant()).param("id", id).param("v", version)
                .update() == 1;
    }

    public boolean deleteAssignment(UUID id, int version) {
        return db.jdbc().sql("delete from att.policy_assignment where tenant_id = :t and id = :id and version = :v")
                .param("t", tenant()).param("id", id).param("v", version).update() == 1;
    }

    public Optional<AssignmentRow> assignment(UUID id) {
        return db.jdbc().sql(ASSIGNMENT_COLUMNS + " where a.tenant_id = :t and a.id = :id")
                .param("t", tenant()).param("id", id).query(PolicyStore::mapAssignment).optional();
    }

    public List<AssignmentRow> assignments(String kind, UUID policySetId) {
        return db.jdbc().sql(ASSIGNMENT_COLUMNS + " " + """
                         where a.tenant_id = :t and (cast(:k as text) is null or a.policy_kind = :k)
                           and (cast(:s as uuid) is null or a.policy_set_id = :s)
                         order by a.policy_kind, a.target_type, a.valid_from""")
                .param("t", tenant()).param("k", kind).param("s", policySetId)
                .query(PolicyStore::mapAssignment).list();
    }

    private static AssignmentRow mapAssignment(ResultSet rs, int n) throws SQLException {
        return new AssignmentRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, UUID.class),
                rs.getString(4), rs.getString(5), rs.getObject(6, UUID.class), rs.getObject(7, UUID.class),
                rs.getString(8), rs.getObject(9, UUID.class), rs.getObject(10, LocalDate.class),
                rs.getObject(11, LocalDate.class), rs.getString(12), rs.getInt(13));
    }

    // ============================================================================================ resolution

    /**
     * The employment's legal entity, org unit and employee group on {@code date}: its primary assignment line in force
     * (else the latest one before the date), the group from the dated classification when one covers the date.
     */
    public Optional<Subject> subject(UUID employmentId, LocalDate date) {
        return db.jdbc().sql("""
                        select a.legal_entity_id, a.org_unit_id,
                               coalesce((select c.employee_category_code from att.ext_hr_employment_classification c
                                          where c.tenant_id = a.tenant_id and c.employment_id = a.employment_id
                                            and c.valid_during @> cast(:d as date)), a.employee_category_code)
                          from att.ext_hr_assignment a
                         where a.tenant_id = :t and a.employment_id = :emp
                         order by (a.valid_during @> cast(:d as date)) desc, (a.assignment_type = 'PRIMARY') desc,
                                  (a.valid_from <= :d) desc,
                                  case when a.valid_from <= :d then a.valid_from end desc nulls last, a.valid_from
                         limit 1""")
                .param("t", tenant()).param("emp", employmentId).param("d", date)
                .query((rs, n) -> new Subject(employmentId, rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getString(3)))
                .optional();
    }

    /**
     * The ACTIVE policy set of {@code kind} for the subject on {@code date}: the most specific matching assignment
     * (EMPLOYMENT, ORG_UNIT, EMPLOYEE_GROUP, LEGAL_ENTITY, TENANT; a group / unit row limited to the legal entity
     * before one without a legal entity). Assignments to an inactive set are skipped.
     */
    public Optional<SetRow> resolve(String kind, Subject s, LocalDate date) {
        return db.jdbc().sql("""
                        select s.id, s.policy_kind, s.code, s.name_vi, s.name_en, s.rules::text, s.status, s.version
                          from att.policy_assignment a
                          join att.policy_set s on s.tenant_id = a.tenant_id and s.id = a.policy_set_id
                         where a.tenant_id = :t and a.policy_kind = :k and a.valid_during @> cast(:d as date)
                           and s.status = 'ACTIVE'
                           and ((a.target_type = 'EMPLOYMENT' and a.employment_id = :emp)
                             or (a.target_type = 'ORG_UNIT' and a.org_unit_id = :ou
                                 and (a.legal_entity_id is null or a.legal_entity_id = :le))
                             or (a.target_type = 'EMPLOYEE_GROUP' and a.employee_group = :g
                                 and (a.legal_entity_id is null or a.legal_entity_id = :le))
                             or (a.target_type = 'LEGAL_ENTITY' and a.legal_entity_id = :le)
                             or a.target_type = 'TENANT')
                         order by case a.target_type when 'EMPLOYMENT' then 1 when 'ORG_UNIT' then 2
                                       when 'EMPLOYEE_GROUP' then 3 when 'LEGAL_ENTITY' then 4 else 5 end,
                                  (a.legal_entity_id is not null) desc
                         limit 1""")
                .param("t", tenant()).param("k", kind).param("d", date).param("emp", s.employmentId())
                .param("ou", s.orgUnitId()).param("le", s.legalEntityId()).param("g", s.employeeGroup())
                .query(this::mapSet).optional();
    }
}
