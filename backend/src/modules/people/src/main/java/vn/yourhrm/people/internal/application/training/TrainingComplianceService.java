package vn.yourhrm.people.internal.application.training;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.EmployeeAccess;
import vn.yourhrm.people.internal.application.training.TrainingService.CourseView;
import vn.yourhrm.people.internal.domain.training.TrainingRules;
import vn.yourhrm.people.internal.domain.training.TrainingRules.Compliance;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.HrJson;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Mandatory training (BR-PPL-102, e.g. the OSH training groups of Decree 44/2016 [verify-legal]): requirement rules
 * (course, scope by legal entity / job title / org unit / location, validity, new-hire grace, alert window), training
 * records entered by HR for training done outside a class, and the compliance report per employee and requirement on a
 * date: COMPLIANT / EXPIRING / EXPIRED / GRACE / MISSING.
 */
@Service
public class TrainingComplianceService {

    public record RequirementInput(String code, String name, UUID courseId, UUID legalEntityId,
            Map<String, Object> appliesTo, Integer validityMonths, Integer newHireGraceDays, Integer alertDaysBefore,
            Boolean active, Integer version) {
    }

    public record RequirementView(UUID id, String code, String name, UUID courseId, String courseCode,
            String courseName, UUID legalEntityId, Map<String, Object> appliesTo, Integer validityMonths,
            int newHireGraceDays, int alertDaysBefore, boolean active, int version) {
    }

    public record RecordInput(UUID employmentId, UUID courseId, String courseName, String provider,
            LocalDate startDate, LocalDate endDate, BigDecimal hours, String resultCode, LocalDate validUntil) {
    }

    public record RecordView(UUID id, UUID personId, UUID employmentId, UUID courseId, String courseCode,
            String courseName, String provider, LocalDate startDate, LocalDate endDate, BigDecimal hours,
            String resultCode, UUID certificateId, LocalDate validUntil) {
    }

    public record ComplianceRow(UUID employmentId, String employeeNo, String employeeName, UUID legalEntityId,
            String requirementCode, String requirementName, String courseCode, LocalDate lastCompleted,
            LocalDate validUntil, String status) {
    }

    private final HrDb db;
    private final HrJson json;
    private final EmployeeAccess access;
    private final TrainingService training;
    private final BusinessClock clock;

    public TrainingComplianceService(HrDb db, HrJson json, EmployeeAccess access, TrainingService training,
            BusinessClock clock) {
        this.db = db;
        this.json = json;
        this.access = access;
        this.training = training;
        this.clock = clock;
    }

    // ================================================================================================ requirements

    @HrTransactional(readOnly = true)
    public List<RequirementView> requirements() {
        return db.jdbc().sql("""
                        select r.*, c.code as course_code, c.name as course_name from hr.training_requirement r
                          join hr.training_course c on c.tenant_id = r.tenant_id and c.id = r.course_id
                         where r.tenant_id = :t order by r.code""")
                .param("t", tenant()).query((rs, n) -> requirement(rs)).list();
    }

    @HrTransactional
    public RequirementView createRequirement(RequirementInput in) {
        RequirementInput v = validated(in);
        UUID id = Ids.newId();
        try {
            db.jdbc().sql("""
                            insert into hr.training_requirement (tenant_id, id, code, name, course_id,
                                   legal_entity_id, applies_to, validity_months, new_hire_grace_days,
                                   alert_days_before, is_active, created_by)
                            values (:t, :id, :code, :name, :c, :le, cast(:a as jsonb), :vm, :g, :al, :act, :actor)""")
                    .param("t", tenant()).param("id", id).param("code", v.code()).param("name", v.name())
                    .param("c", v.courseId()).param("le", v.legalEntityId()).param("a", json.write(v.appliesTo()))
                    .param("vm", v.validityMonths()).param("g", v.newHireGraceDays()).param("al", v.alertDaysBefore())
                    .param("act", v.active() == null || v.active()).param("actor", TrainingService.actor()).update();
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("duplicate-code", "Requirement code " + v.code() + " already exists");
        }
        return requirement(id);
    }

    @HrTransactional
    public RequirementView updateRequirement(UUID id, RequirementInput in) {
        RequirementView cur = requirement(id);
        RequirementInput v = validated(new RequirementInput(cur.code(), in.name(), in.courseId(), in.legalEntityId(),
                in.appliesTo(), in.validityMonths(), in.newHireGraceDays(), in.alertDaysBefore(), in.active(),
                in.version()));
        int n = db.jdbc().sql("""
                        update hr.training_requirement set name = :name, course_id = :c, legal_entity_id = :le,
                               applies_to = cast(:a as jsonb), validity_months = :vm, new_hire_grace_days = :g,
                               alert_days_before = :al, is_active = :act, updated_by = :actor, version = version + 1
                         where tenant_id = :t and id = :id and version = :v""")
                .param("name", v.name()).param("c", v.courseId()).param("le", v.legalEntityId())
                .param("a", json.write(v.appliesTo())).param("vm", v.validityMonths()).param("g", v.newHireGraceDays())
                .param("al", v.alertDaysBefore()).param("act", v.active() == null || v.active())
                .param("actor", TrainingService.actor()).param("t", tenant()).param("id", id)
                .param("v", in.version() == null ? -1 : in.version()).update();
        if (n == 0) {
            throw TrainingService.stale();
        }
        return requirement(id);
    }

    private RequirementInput validated(RequirementInput in) {
        String code = TrainingService.trim(in.code());
        String name = TrainingService.trim(in.name());
        if (code == null || name == null || in.courseId() == null) {
            throw ApiException.unprocessable("required", "Code, name and course are required");
        }
        training.course(in.courseId());
        Map<String, Object> applies = in.appliesTo() == null ? Map.of() : in.appliesTo();
        for (String k : applies.keySet()) {
            if (!List.of("jobTitleIds", "orgUnitIds", "locationIds").contains(k)) {
                throw ApiException.unprocessable("invalid-applies-to", "Unknown filter " + k);
            }
            uuids(applies.get(k));
        }
        if (in.validityMonths() != null && in.validityMonths() <= 0) {
            throw ApiException.unprocessable("invalid-validity", "The validity is a positive number of months");
        }
        int grace = in.newHireGraceDays() == null ? 30 : in.newHireGraceDays();
        int alert = in.alertDaysBefore() == null ? 30 : in.alertDaysBefore();
        if (grace < 0 || alert < 0) {
            throw ApiException.unprocessable("invalid-days", "Day counts are not negative");
        }
        return new RequirementInput(code, name, in.courseId(), in.legalEntityId(), applies, in.validityMonths(),
                grace, alert, in.active(), in.version());
    }

    private RequirementView requirement(UUID id) {
        return db.jdbc().sql("""
                        select r.*, c.code as course_code, c.name as course_name from hr.training_requirement r
                          join hr.training_course c on c.tenant_id = r.tenant_id and c.id = r.course_id
                         where r.tenant_id = :t and r.id = :id""")
                .param("t", tenant()).param("id", id).query((rs, n) -> requirement(rs)).optional()
                .orElseThrow(() -> ApiException.notFound("Training requirement", id));
    }

    private RequirementView requirement(ResultSet rs) throws SQLException {
        return new RequirementView(rs.getObject("id", UUID.class), rs.getString("code"), rs.getString("name"),
                rs.getObject("course_id", UUID.class), rs.getString("course_code"), rs.getString("course_name"),
                rs.getObject("legal_entity_id", UUID.class), json.map(rs.getString("applies_to")),
                (Integer) rs.getObject("validity_months"), rs.getInt("new_hire_grace_days"),
                rs.getInt("alert_days_before"), rs.getBoolean("is_active"), rs.getInt("version"));
    }

    // ================================================================================================ records

    /** HR records training done outside a class (e.g. an external OSH course with its certificate). */
    @HrTransactional
    public RecordView addRecord(RecordInput in) {
        if (in.employmentId() == null) {
            throw ApiException.unprocessable("employment-required", "Name the employee");
        }
        access.require(PeoplePermissions.TRAINING_UPDATE, in.employmentId(), clock.today());
        CourseView c = in.courseId() == null ? null : training.course(in.courseId());
        String name = c != null ? c.name() : TrainingService.trim(in.courseName());
        if (name == null || in.startDate() == null || (in.endDate() != null && in.endDate().isBefore(in.startDate()))) {
            throw ApiException.unprocessable("required", "The course and a valid start / end are required");
        }
        String result = in.resultCode() == null ? "PASS" : in.resultCode().toUpperCase(java.util.Locale.ROOT);
        if (!List.of("PASS", "FAIL").contains(result)) {
            throw ApiException.unprocessable("invalid-result", "The result is PASS or FAIL");
        }
        LocalDate end = in.endDate() == null ? in.startDate() : in.endDate();
        LocalDate valid = in.validUntil() != null ? in.validUntil()
                : c != null && c.validityMonths() != null ? end.plusMonths(c.validityMonths()).minusDays(1) : null;
        UUID person = db.jdbc().sql("select person_id from hr.employment where tenant_id = :t and id = :e")
                .param("t", tenant()).param("e", in.employmentId()).query(UUID.class).single();
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into hr.training_record (tenant_id, id, person_id, employment_id, course_code,
                               course_name, provider, start_date, end_date, hours_qty, result_code, course_id,
                               valid_until, created_by)
                        values (:t, :id, :p, :e, :cc, :cn, :prov, :s, :end, :h, :r, :c, :v, :actor)""")
                .param("t", tenant()).param("id", id).param("p", person).param("e", in.employmentId())
                .param("cc", c == null ? null : c.code()).param("cn", name)
                .param("prov", TrainingService.trim(in.provider())).param("s", in.startDate()).param("end", end)
                .param("h", in.hours()).param("r", result).param("c", c == null ? null : c.id()).param("v", valid)
                .param("actor", TrainingService.actor()).update();
        return records(in.employmentId()).stream().filter(r -> r.id().equals(id)).findFirst().orElseThrow();
    }

    @HrTransactional(readOnly = true)
    public List<RecordView> records(UUID employmentId) {
        access.require(PeoplePermissions.TRAINING_VIEW, employmentId, clock.today());
        UUID person = db.jdbc().sql("select person_id from hr.employment where tenant_id = :t and id = :e")
                .param("t", tenant()).param("e", employmentId).query(UUID.class).single();
        return db.jdbc().sql("""
                        select * from hr.training_record where tenant_id = :t and person_id = :p
                         order by start_date desc""")
                .param("t", tenant()).param("p", person)
                .query((rs, n) -> new RecordView(rs.getObject("id", UUID.class), rs.getObject("person_id", UUID.class),
                        rs.getObject("employment_id", UUID.class), rs.getObject("course_id", UUID.class),
                        rs.getString("course_code"), rs.getString("course_name"), rs.getString("provider"),
                        rs.getObject("start_date", LocalDate.class), rs.getObject("end_date", LocalDate.class),
                        rs.getBigDecimal("hours_qty"), rs.getString("result_code"),
                        rs.getObject("certificate_id", UUID.class), rs.getObject("valid_until", LocalDate.class)))
                .list();
    }

    // ================================================================================================ report

    /**
     * Compliance of every ACTIVE employee in the user's {@code hr.training.view} scope with every active requirement
     * that applies to them (legal entity, and the job title / org unit / location of the primary assignment on
     * {@code asOf}). The last passed training of the course counts (by course id, or course code for older records).
     */
    @HrTransactional(readOnly = true)
    public List<ComplianceRow> compliance(LocalDate asOfOrNull, UUID legalEntityId, String status) {
        LocalDate asOf = asOfOrNull == null ? clock.today() : asOfOrNull;
        var scope = access.scope(PeoplePermissions.TRAINING_VIEW, asOf, "s");
        List<ComplianceRow> out = new ArrayList<>();
        for (RequirementView r : requirements()) {
            if (!r.active()) {
                continue;
            }
            List<UUID> jobs = uuids(r.appliesTo().get("jobTitleIds"));
            List<UUID> ous = uuids(r.appliesTo().get("orgUnitIds"));
            List<UUID> locs = uuids(r.appliesTo().get("locationIds"));
            CourseView c = training.course(r.courseId());
            Integer validity = r.validityMonths() != null ? r.validityMonths() : c.validityMonths();
            List<ComplianceRow> rows = db.jdbc().sql("select e.id, e.employee_no, p.full_name, e.legal_entity_id, "
                            + "e.hire_date, last.end_date, last.valid_until from "
                            + EmployeeAccess.EMPLOYMENT_SCOPE_JOIN + " " + """
                             join hr.person p on p.tenant_id = e.tenant_id and p.id = e.person_id
                             left join lateral (select tr.end_date, tr.valid_until from hr.training_record tr
                                    where tr.tenant_id = e.tenant_id and tr.person_id = e.person_id
                                      and (tr.course_id = :course or (tr.course_id is null and tr.course_code = :cc))
                                      and coalesce(tr.result_code, 'PASS') = 'PASS'
                                      and coalesce(tr.end_date, tr.start_date) <= :asOf
                                    order by coalesce(tr.end_date, tr.start_date) desc limit 1) last on true
                            where e.tenant_id = :t and e.status = 'ACTIVE'
                              and (cast(:rle as uuid) is null or e.legal_entity_id = :rle)
                              and (cast(:le as uuid) is null or e.legal_entity_id = :le)
                              and (:noJob or pa.job_title_id in (:jobs))
                              and (:noOu or pa.org_unit_id in (:ous))
                              and (:noLoc or pa.location_id in (:locs))
                              and""" + " " + scope.sql() + " order by e.employee_no")
                    .param("t", tenant()).param("asOf", asOf).param("course", c.id()).param("cc", c.code())
                    .param("rle", r.legalEntityId()).param("le", legalEntityId)
                    .param("noJob", jobs.isEmpty()).param("jobs", jobs.isEmpty() ? List.of(Ids.newId()) : jobs)
                    .param("noOu", ous.isEmpty()).param("ous", ous.isEmpty() ? List.of(Ids.newId()) : ous)
                    .param("noLoc", locs.isEmpty()).param("locs", locs.isEmpty() ? List.of(Ids.newId()) : locs)
                    .params(scope.params())
                    .query((rs, n) -> {
                        LocalDate last = rs.getObject(6, LocalDate.class);
                        LocalDate valid = rs.getObject(7, LocalDate.class);
                        if (last != null && valid == null && validity != null) {
                            valid = last.plusMonths(validity).minusDays(1);
                        }
                        Compliance st = TrainingRules.compliance(asOf, last, valid, rs.getObject(5, LocalDate.class),
                                r.newHireGraceDays(), r.alertDaysBefore());
                        return new ComplianceRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                                rs.getObject(4, UUID.class), r.code(), r.name(), c.code(), last, valid, st.name());
                    }).list();
            rows.stream().filter(x -> status == null || status.equalsIgnoreCase(x.status())).forEach(out::add);
        }
        return out;
    }

    /** The compliance report as CSV (UTF-8 with BOM for Excel). */
    @HrTransactional(readOnly = true)
    public String complianceCsv(LocalDate asOf, UUID legalEntityId, String status) {
        StringBuilder b = new StringBuilder("﻿");
        b.append("employee_no,employee_name,requirement,course,last_completed,valid_until,status\n");
        for (ComplianceRow r : compliance(asOf, legalEntityId, status)) {
            b.append(csv(r.employeeNo())).append(',').append(csv(r.employeeName())).append(',')
                    .append(csv(r.requirementCode())).append(',').append(csv(r.courseCode())).append(',')
                    .append(r.lastCompleted() == null ? "" : r.lastCompleted()).append(',')
                    .append(r.validUntil() == null ? "" : r.validUntil()).append(',').append(r.status()).append('\n');
        }
        return b.toString();
    }

    private static String csv(String s) {
        if (s == null) {
            return "";
        }
        String v = s.startsWith("=") || s.startsWith("+") || s.startsWith("-") || s.startsWith("@") ? "'" + s : s;
        return v.contains(",") || v.contains("\"") || v.contains("\n") ? "\"" + v.replace("\"", "\"\"") + "\"" : v;
    }

    private static List<UUID> uuids(Object o) {
        List<UUID> out = new ArrayList<>();
        if (o instanceof List<?> l) {
            for (Object x : l) {
                try {
                    out.add(UUID.fromString(String.valueOf(x)));
                } catch (IllegalArgumentException e) {
                    throw ApiException.unprocessable("invalid-applies-to", "Invalid id " + x);
                }
            }
        }
        return out;
    }

    private static UUID tenant() {
        return TrainingService.tenant();
    }
}
