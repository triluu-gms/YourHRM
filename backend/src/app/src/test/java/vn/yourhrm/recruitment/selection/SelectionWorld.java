package vn.yourhrm.recruitment.selection;

import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * Test data of the selection slice (Dev3). Rows of the other slices (requisition, opening, candidate, application) are
 * inserted by admin SQL, as the round plan prescribes.
 */
final class SelectionWorld {

    static final String[] ALL = {RecruitmentPermissions.INTERVIEW_VIEW, RecruitmentPermissions.INTERVIEW_MANAGE,
            RecruitmentPermissions.SCORECARD_SUBMIT, RecruitmentPermissions.SCORECARD_VIEW,
            RecruitmentPermissions.ASSESSMENT_VIEW, RecruitmentPermissions.ASSESSMENT_MANAGE,
            RecruitmentPermissions.OFFER_VIEW, RecruitmentPermissions.OFFER_MANAGE,
            RecruitmentPermissions.OFFER_COMPENSATION_VIEW, RecruitmentPermissions.OFFER_RESPOND,
            RecruitmentPermissions.SELECTION_REPORT_VIEW};

    final JdbcTemplate admin;
    final TestFixtures fix;
    final UUID tenant;
    final UUID le;
    final UUID location;
    final TestFixtures.OrgUnit unit;
    final TestFixtures.OrgUnit otherUnit;
    final TestUser recruiter;

    SelectionWorld(JdbcTemplate admin, TestFixtures fix, String slug) {
        this.admin = admin;
        this.fix = fix;
        tenant = fix.tenant(slug);
        le = fix.legalEntity(tenant, "LE1");
        location = fix.location(tenant, le, "HN");
        unit = fix.orgUnit(tenant, "REC", null, le, location, TestFixtures.EPOCH, null);
        otherUnit = fix.orgUnit(tenant, "OTHER", null, le, location, TestFixtures.EPOCH, null);
        recruiter = user("recruiter", "TENANT", List.of(), ALL);
    }

    String suffix() {
        return tenant.toString().substring(24);
    }

    /** A user with a role of {@code permissions} at {@code scopeType} (ORG_UNIT: the given units, with subtree). */
    TestUser user(String name, String scopeType, List<UUID> scopeIds, String... permissions) {
        UUID role = fix.role(tenant, "R_" + name.toUpperCase() + "_" + Ids.newId().toString().substring(30), false,
                permissions);
        TestUser u = fix.user(tenant, name + "-" + Ids.newId().toString().substring(28) + "-" + suffix()
                + "@test.local");
        fix.assign(u, role, scopeType, scopeIds, true, TestFixtures.EPOCH, null);
        return u;
    }

    /** An ACTIVE user linked to an employment (a possible panelist, BR-REC-039). */
    TestUser employee(String name, String... permissions) {
        TestUser u = permissions.length == 0
                ? fix.user(tenant, name + "-" + Ids.newId().toString().substring(28) + "-" + suffix() + "@test.local")
                : user(name, "TENANT", List.of(), permissions);
        admin.update("update core.user_account set employment_id = ?, display_name = ? where tenant_id = ? and id = ?",
                Ids.newId(), "Nhân viên " + name, tenant, u.userId());
        return u;
    }

    record App(UUID requisition, UUID opening, UUID candidate, UUID application) {
    }

    /** Requisition (APPROVED, vacancies), opening, candidate and an ACTIVE application in {@code orgUnit}. */
    App application(TestFixtures.OrgUnit orgUnit, int vacancies, UUID gradeId, String birthDate) {
        UUID req = Ids.newId();
        admin.update("""
                insert into rec.requisition (tenant_id, id, code, legal_entity_id, org_unit_id, grade_id,
                       classification, vacancies, reason, work_location_id, status, contract_type_code)
                values (?, ?, ?, ?, ?, ?, 'UNPLANNED', ?, 'NEW', ?, 'APPROVED', 'INDEFINITE')""",
                tenant, req, "REQ-" + req.toString().substring(28), le, orgUnit.id(), gradeId, vacancies, location);
        UUID opening = Ids.newId();
        admin.update("""
                insert into rec.job_opening (tenant_id, id, requisition_id, code, title_vi, vacancies, status,
                       job_level_code, work_location_id)
                values (?, ?, ?, ?, 'Kỹ sư phần mềm', ?, 'OPEN', 'COLLEGE_OR_ABOVE', ?)""",
                tenant, opening, req, "JO-" + opening.toString().substring(28), vacancies, location);
        UUID candidate = Ids.newId();
        admin.update("""
                insert into rec.candidate (tenant_id, id, full_name, birth_date, nationality_code)
                values (?, ?, 'Trần Thị Ứng Viên', cast(? as date), 'VN')""", tenant, candidate, birthDate);
        UUID app = Ids.newId();
        admin.update("""
                insert into rec.application (tenant_id, id, candidate_id, job_opening_id, source_channel)
                values (?, ?, ?, ?, 'CAREER_SITE')""", tenant, app, candidate, opening);
        return new App(req, opening, candidate, app);
    }

    App application() {
        return application(unit, 2, null, "1995-03-10");
    }
}
