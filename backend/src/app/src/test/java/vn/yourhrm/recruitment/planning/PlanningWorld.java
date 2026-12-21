package vn.yourhrm.recruitment.planning;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import java.math.BigDecimal;
import java.sql.Date;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * A tenant for the planning slice's ITs: one legal entity with two org units (the first managed by {@code manager}),
 * a planner / recruiter with every Dev1 permission (TENANT scope, plus {@code hr.employee.view} for the actuals), an
 * HR admin who approves plans (role code HR_ADMIN) and a grade with a Payroll band.
 */
record PlanningWorld(UUID tenant, UUID le, TestFixtures.OrgUnit unit, TestFixtures.OrgUnit unit2, TestUser planner,
        TestUser manager, TestUser hrAdmin, UUID grade) {

    static final String BASE = "/api/v1/recruitment";

    static final List<String> ALL = List.of(RecruitmentPermissions.PLAN_VIEW, RecruitmentPermissions.PLAN_UPDATE,
            RecruitmentPermissions.PLAN_COST_VIEW, RecruitmentPermissions.REQUISITION_VIEW,
            RecruitmentPermissions.REQUISITION_CREATE, RecruitmentPermissions.REQUISITION_UPDATE,
            RecruitmentPermissions.REQUISITION_COMPENSATION_VIEW, RecruitmentPermissions.OPENING_VIEW,
            RecruitmentPermissions.OPENING_UPDATE, RecruitmentPermissions.POSTING_PUBLISH,
            RecruitmentPermissions.INTERNAL_BOARD_SELF, RecruitmentPermissions.CAREER_SITE_SERVE,
            RecruitmentPermissions.PLANNING_REPORT_VIEW);

    static PlanningWorld create(JdbcTemplate admin, TestFixtures fix, String slug) {
        UUID tenant = fix.tenant(slug);
        UUID le = fix.legalEntity(tenant, "LE1");
        TestFixtures.OrgUnit unit = fix.orgUnit(tenant, "SALES", null, le, null, TestFixtures.EPOCH, null);
        TestFixtures.OrgUnit unit2 = fix.orgUnit(tenant, "OPS", null, le, null, TestFixtures.EPOCH, null);
        String suffix = tenant.toString().substring(24);
        TestUser manager = fix.user(tenant, "mgr-" + suffix + "@test.local");
        admin.update("update core.org_unit_version set manager_user_id = ? where org_unit_id in (?, ?)",
                manager.userId(), unit.id(), unit2.id());
        List<String> perms = new ArrayList<>(ALL);
        perms.add("hr.employee.view");
        UUID role = fix.role(tenant, "REC_ALL", false, perms.toArray(String[]::new));
        TestUser planner = fix.user(tenant, "rec-" + suffix + "@test.local");
        fix.assign(planner, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        UUID hrRole = fix.role(tenant, "HR_ADMIN", false, RecruitmentPermissions.PLAN_VIEW);
        TestUser hrAdmin = fix.user(tenant, "hra-" + suffix + "@test.local");
        fix.assign(hrAdmin, hrRole, "LEGAL_ENTITY", List.of(le), true, TestFixtures.EPOCH, null);
        UUID grade = Ids.newId();
        admin.update("""
                insert into pay.grade_band (tenant_id, grade_id, min_amount, max_amount, valid_from)
                values (?, ?, 20000000, 30000000, ?)""", tenant, grade, Date.valueOf(TestFixtures.EPOCH));
        return new PlanningWorld(tenant, le, unit, unit2, planner, manager, hrAdmin, grade);
    }

    /** A user with only {@code permissions}, scoped as given. */
    TestUser userWith(TestFixtures fix, String scopeType, List<UUID> scopeIds, String... permissions) {
        UUID role = fix.role(tenant, "R_" + Ids.newId().toString().substring(24), false, permissions);
        TestUser u = fix.user(tenant, "u-" + Ids.newId().toString().substring(24) + "@test.local");
        fix.assign(u, role, scopeType, scopeIds, true, TestFixtures.EPOCH, null);
        return u;
    }

    static RequestPostProcessor as(TestUser user) {
        return jwt().jwt(j -> j.subject(user.identityId().toString()).claim("tenant_id", user.tenantId().toString()));
    }

    /** Acts on the pending Core task of {@code subjectId} (APPROVE, REJECT, RETURN ...). */
    static void decide(MockMvc mvc, JdbcTemplate admin, TestUser approver, UUID subjectId, String action)
            throws Exception {
        UUID task = admin.queryForObject("""
                select t.id from core.workflow_task t
                  join core.workflow_instance i on i.tenant_id = t.tenant_id and i.id = t.workflow_instance_id
                 where i.subject_id = ? and t.status = 'PENDING'""", UUID.class, subjectId);
        mvc.perform(post("/api/v1/core/workflow/tasks/" + task + "/actions").with(as(approver))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"" + action + "\",\"comment\":\"ok\"}"))
                .andExpect(status().isNoContent());
    }

    static BigDecimal money(JdbcTemplate admin, String sql, Object... args) {
        return admin.queryForObject(sql, BigDecimal.class, args);
    }

    static LocalDate d(String iso) {
        return LocalDate.parse(iso);
    }
}
