package vn.yourhrm.people.internal.application.gradeprogression;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.EmployeeAccess;
import vn.yourhrm.people.internal.application.masschange.MassChangeService;
import vn.yourhrm.people.internal.application.masschange.MassChangeService.BatchView;
import vn.yourhrm.people.internal.domain.gradeprogression.GradeStep;
import vn.yourhrm.people.internal.domain.gradeprogression.GradeStep.Version;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Dev1 ppl-p2, BR-PPL-042: periodic grade step. People keeps the step rule of each Core grade (interval, next grade;
 * Core's grade catalogue has no interval) and the extensions of an employee's step period (manual, or from a
 * disciplinary sanction: {@link #extendForDiscipline}). It computes each employee's eligibility date from the start of
 * the uninterrupted holding of the current grade, lists who is due, and proposes the steps as a DRAFT mass change
 * (reason GRADE_STEP, per employee its next grade from its eligibility date) that goes through the usual approval.
 */
@Service
public class GradeProgressionService {

    public static final String REASON = "GRADE_STEP";

    public record Rule(UUID id, UUID gradeId, int intervalMonths, UUID nextGradeId, LocalDate validFrom,
            LocalDate validTo, String note) {
    }

    public record Extension(UUID id, UUID employmentId, int months, LocalDate effectiveDate, String sourceType,
            UUID sourceRef, String reason, String status) {
    }

    public record Eligibility(UUID employmentId, String employeeNo, String fullName, UUID legalEntityId,
            UUID gradeId, LocalDate gradeStart, Integer intervalMonths, int extensionMonths, LocalDate eligibleOn,
            UUID nextGradeId, boolean due) {
    }

    private final HrDb db;
    private final EmployeeAccess access;
    private final MassChangeService massChanges;
    private final BusinessClock clock;

    public GradeProgressionService(HrDb db, EmployeeAccess access, MassChangeService massChanges,
            BusinessClock clock) {
        this.db = db;
        this.access = access;
        this.massChanges = massChanges;
        this.clock = clock;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID user() {
        return TenantContext.current().userAccountId();
    }

    // ------------------------------------------------------------------------------------------------ rules

    @HrTransactional(readOnly = true)
    public List<Rule> rules(LocalDate asOf) {
        return db.jdbc().sql("""
                        select * from hr.grade_progression_rule where tenant_id = :t
                           and (cast(:d as date) is null or valid_during @> cast(:d as date))
                         order by grade_id, valid_from""")
                .param("t", tenant()).param("d", asOf).query((rs, n) -> new Rule(rs.getObject("id", UUID.class),
                        rs.getObject("grade_id", UUID.class), rs.getInt("interval_months"),
                        rs.getObject("next_grade_id", UUID.class), rs.getObject("valid_from", LocalDate.class),
                        rs.getObject("valid_to", LocalDate.class), rs.getString("note")))
                .list();
    }

    /** A new rule of a grade from {@code validFrom}; the grade's open rule (if older) ends that day. */
    @HrTransactional
    public Rule createRule(UUID gradeId, int intervalMonths, UUID nextGradeId, LocalDate validFrom, String note) {
        if (gradeId == null || validFrom == null || intervalMonths < 1 || intervalMonths > 240
                || gradeId.equals(nextGradeId)) {
            throw ApiException.unprocessable("invalid-grade-rule",
                    "gradeId, validFrom and an interval of 1-240 months are required; next grade differs");
        }
        db.jdbc().sql("""
                        update hr.grade_progression_rule set valid_to = :f, version = version + 1, updated_by = :u
                         where tenant_id = :t and grade_id = :g and valid_to is null and valid_from < :f""")
                .param("f", validFrom).param("u", user()).param("t", tenant()).param("g", gradeId).update();
        UUID id = Ids.newId();
        try {
            db.jdbc().sql("""
                            insert into hr.grade_progression_rule (tenant_id, id, grade_id, interval_months,
                                   next_grade_id, valid_from, note, created_by, updated_by)
                            values (:t, :id, :g, :m, :n, :f, :note, :u, :u)""")
                    .param("t", tenant()).param("id", id).param("g", gradeId).param("m", intervalMonths)
                    .param("n", nextGradeId).param("f", validFrom).param("note", note).param("u", user()).update();
        } catch (DataIntegrityViolationException e) {
            throw ApiException.conflict("grade-rule-overlap", "The grade already has a rule from that date");
        }
        return new Rule(id, gradeId, intervalMonths, nextGradeId, validFrom, null, note);
    }

    @HrTransactional
    public void endRule(UUID ruleId, LocalDate validTo) {
        int n = db.jdbc().sql("""
                        update hr.grade_progression_rule set valid_to = :to, version = version + 1, updated_by = :u
                         where tenant_id = :t and id = :id and valid_from < :to""")
                .param("to", validTo).param("u", user()).param("t", tenant()).param("id", ruleId).update();
        if (n == 0) {
            throw ApiException.unprocessable("invalid-rule-end", "Unknown rule or end not after its start");
        }
    }

    // ------------------------------------------------------------------------------------------------ extensions

    @HrTransactional
    public Extension extend(UUID employmentId, int months, LocalDate effectiveDate, String reason) {
        access.require(PeoplePermissions.GRADE_PROGRESSION_MANAGE, employmentId, clock.today());
        return insertExtension(employmentId, months, effectiveDate, "MANUAL", null, reason);
    }

    /**
     * Extension from a disciplinary sanction (BR-PPL-081/082, Dev3). Idempotent on the case id. PPL-INTEGRATE: Dev3's
     * discipline service calls it when a sanction with a step-period extension takes effect.
     */
    @HrTransactional
    public Extension extendForDiscipline(UUID employmentId, int months, LocalDate effectiveDate, UUID caseId,
            String reason) {
        return db.jdbc().sql("""
                        select * from hr.grade_progression_extension where tenant_id = :t and employment_id = :e
                           and source_type = 'DISCIPLINE' and source_ref = :c and status = 'ACTIVE'""")
                .param("t", tenant()).param("e", employmentId).param("c", caseId).query(this::extension).optional()
                .orElseGet(() -> insertExtension(employmentId, months, effectiveDate, "DISCIPLINE", caseId, reason));
    }

    @HrTransactional
    public void cancelExtension(UUID extensionId) {
        UUID employment = db.jdbc().sql("""
                        select employment_id from hr.grade_progression_extension where tenant_id = :t and id = :id""")
                .param("t", tenant()).param("id", extensionId).query(UUID.class).optional()
                .orElseThrow(() -> ApiException.notFound("Extension", extensionId));
        access.require(PeoplePermissions.GRADE_PROGRESSION_MANAGE, employment, clock.today());
        db.jdbc().sql("""
                        update hr.grade_progression_extension set status = 'CANCELLED', version = version + 1,
                               updated_by = :u where tenant_id = :t and id = :id""")
                .param("u", user()).param("t", tenant()).param("id", extensionId).update();
    }

    @HrTransactional(readOnly = true)
    public List<Extension> extensions(UUID employmentId) {
        access.require(PeoplePermissions.GRADE_PROGRESSION_VIEW, employmentId, clock.today());
        return db.jdbc().sql("""
                        select * from hr.grade_progression_extension where tenant_id = :t and employment_id = :e
                         order by effective_date""")
                .param("t", tenant()).param("e", employmentId).query(this::extension).list();
    }

    private Extension insertExtension(UUID employmentId, int months, LocalDate effectiveDate, String source,
            UUID sourceRef, String reason) {
        if (months < 1 || months > 60 || effectiveDate == null || reason == null || reason.isBlank()) {
            throw ApiException.unprocessable("invalid-extension", "1-60 months, an effective date and a reason");
        }
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into hr.grade_progression_extension (tenant_id, id, employment_id, extension_months,
                               effective_date, source_type, source_ref, reason, created_by, updated_by)
                        values (:t, :id, :e, :m, :d, :s, :r, :reason, :u, :u)""")
                .param("t", tenant()).param("id", id).param("e", employmentId).param("m", months)
                .param("d", effectiveDate).param("s", source).param("r", sourceRef).param("reason", reason.strip())
                .param("u", user()).update();
        return new Extension(id, employmentId, months, effectiveDate, source, sourceRef, reason.strip(), "ACTIVE");
    }

    private Extension extension(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new Extension(rs.getObject("id", UUID.class), rs.getObject("employment_id", UUID.class),
                rs.getInt("extension_months"), rs.getObject("effective_date", LocalDate.class),
                rs.getString("source_type"), rs.getObject("source_ref", UUID.class), rs.getString("reason"),
                rs.getString("status"));
    }

    // ------------------------------------------------------------------------------------------------ eligibility

    @HrTransactional(readOnly = true)
    public Eligibility eligibility(UUID employmentId, LocalDate asOf) {
        LocalDate d = asOf == null ? clock.today() : asOf;
        access.require(PeoplePermissions.GRADE_PROGRESSION_VIEW, employmentId, d);
        return compute(d, 0, "e.id = :emp", Map.of("emp", employmentId)).stream().findFirst()
                .orElseThrow(() -> ApiException.notFound("Employment", employmentId));
    }

    /** Employees in scope whose eligibility date falls on or before {@code asOf + withinDays}, earliest first. */
    @HrTransactional(readOnly = true)
    public List<Eligibility> due(LocalDate asOf, int withinDays) {
        LocalDate d = asOf == null ? clock.today() : asOf;
        var scope = access.scope(PeoplePermissions.GRADE_PROGRESSION_VIEW, d, "s");
        Map<String, Object> params = new HashMap<>(scope.params());
        return compute(d, Math.max(0, withinDays), scope.sql(), params).stream().filter(Eligibility::due)
                .sorted(Comparator.comparing(Eligibility::eligibleOn)).toList();
    }

    /**
     * DRAFT mass changes (one per legal entity) moving the due employees that have a next grade to it, each from its
     * eligibility date (or {@code from}, when later).
     */
    @HrTransactional
    public List<BatchView> propose(LocalDate asOf, int withinDays, LocalDate from, String title) {
        LocalDate d = asOf == null ? clock.today() : asOf;
        Map<UUID, Map<UUID, Map<String, Object>>> byLe = new LinkedHashMap<>();
        for (Eligibility e : due(d, withinDays)) {
            if (e.nextGradeId() == null) {
                continue;
            }
            LocalDate eff = from != null && from.isAfter(e.eligibleOn()) ? from : e.eligibleOn();
            byLe.computeIfAbsent(e.legalEntityId(), k -> new LinkedHashMap<>()).put(e.employmentId(),
                    Map.of("gradeId", e.nextGradeId().toString(), "effectiveDate", eff.toString()));
        }
        if (byLe.isEmpty()) {
            throw ApiException.unprocessable("nobody-due", "No employee with a next grade is due");
        }
        List<BatchView> out = new ArrayList<>();
        for (var le : byLe.values()) {
            out.add(massChanges.createWithTargets(title == null || title.isBlank() ? "Nâng bậc định kỳ " + d : title,
                    REASON, from != null ? from : d, le, "BR-PPL-042"));
        }
        return out;
    }

    private record Row(UUID employmentId, String employeeNo, String fullName, UUID le, Version version) {
    }

    private List<Eligibility> compute(LocalDate asOf, int withinDays, String where, Map<String, Object> params) {
        var spec = db.jdbc().sql("select e.id, e.employee_no, p.full_name, e.legal_entity_id, a.valid_from,"
                        + " a.valid_to, a.grade_id from " + EmployeeAccess.EMPLOYMENT_SCOPE_JOIN + """
                          join hr.person p on p.tenant_id = e.tenant_id and p.id = e.person_id
                          join hr.assignment a on a.tenant_id = e.tenant_id and a.employment_id = e.id
                               and a.assignment_type = 'PRIMARY' and a.superseded_at is null
                               and a.valid_from <= cast(:asOf as date)
                         where e.tenant_id = :t and e.status in ('ACTIVE', 'SUSPENDED') and""" + " " + where
                        + " order by e.id, a.valid_from desc")
                .param("t", tenant()).param("asOf", asOf);
        for (var p : params.entrySet()) {
            spec = spec.param(p.getKey(), p.getValue());
        }
        Map<UUID, List<Row>> byEmployment = new LinkedHashMap<>();
        spec.query((rs, n) -> new Row(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getObject(4, UUID.class), new Version(rs.getObject(5, LocalDate.class),
                        rs.getObject(6, LocalDate.class), rs.getObject(7, UUID.class))))
                .list().forEach(r -> byEmployment.computeIfAbsent(r.employmentId(), k -> new ArrayList<>()).add(r));
        if (byEmployment.isEmpty()) {
            return List.of();
        }
        Map<UUID, Rule> rules = new HashMap<>();
        rules(asOf).forEach(r -> rules.put(r.gradeId(), r));
        Map<UUID, List<Extension>> extensions = new HashMap<>();
        db.jdbc().sql("""
                        select * from hr.grade_progression_extension where tenant_id = :t and status = 'ACTIVE'
                           and employment_id in (select x::uuid from jsonb_array_elements_text(cast(:ids as jsonb)) x)""")
                .param("t", tenant()).param("ids", "[" + String.join(",", byEmployment.keySet().stream()
                        .map(id -> "\"" + id + "\"").toList()) + "]")
                .query(this::extension).list()
                .forEach(x -> extensions.computeIfAbsent(x.employmentId(), k -> new ArrayList<>()).add(x));
        LocalDate horizon = asOf.plusDays(withinDays);
        List<Eligibility> out = new ArrayList<>();
        for (var e : byEmployment.entrySet()) {
            Row first = e.getValue().getFirst();
            LocalDate start = GradeStep.gradeStart(e.getValue().stream().map(Row::version).toList(), asOf);
            UUID grade = start == null ? null : e.getValue().stream().map(Row::version)
                    .filter(v -> !v.validFrom().isAfter(asOf)).findFirst().map(Version::gradeId).orElse(null);
            Rule rule = grade == null ? null : rules.get(grade);
            int ext = start == null ? 0 : extensions.getOrDefault(e.getKey(), List.of()).stream()
                    .filter(x -> !x.effectiveDate().isBefore(start)).mapToInt(Extension::months).sum();
            LocalDate eligible = rule == null ? null : GradeStep.eligibleOn(start, rule.intervalMonths(), ext);
            out.add(new Eligibility(e.getKey(), first.employeeNo(), first.fullName(), first.le(), grade, start,
                    rule == null ? null : rule.intervalMonths(), ext, eligible,
                    rule == null ? null : rule.nextGradeId(), eligible != null && !eligible.isAfter(horizon)));
        }
        return out;
    }
}
