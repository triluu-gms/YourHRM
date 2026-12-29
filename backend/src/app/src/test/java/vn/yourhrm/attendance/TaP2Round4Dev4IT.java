package vn.yourhrm.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.internal.application.signoff.SignoffCatalogues;
import vn.yourhrm.core.api.SystemRoles;
import vn.yourhrm.core.internal.application.CoreUserLifecycleJob;
import vn.yourhrm.core.internal.application.SystemRoleService;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * T&amp;A phase 2 round 4, Dev4 (decisions D-ta-r3-dev4-02 / 03):
 * <ul>
 *   <li>03: the HR_ADMIN system role template carries {@code att.timesheet_dispute.close} (next to the
 *       {@code att.timesheet.*} permissions), the self-service and line-manager roles do not; a tenant provisioned on
 *       an older template version receives it from Core's daily job ({@code SYSTEM_ROLES} step), once;</li>
 *   <li>02: a user holding only the HR_ADMIN system role sees the answers of the period, closes a comment-only dispute
 *       and both the close response and the HR list show who closed it, when and why.</li>
 * </ul>
 */
class TaP2Round4Dev4IT extends TaPhase2Dev4Base {

    static final String CLOSE = AttendancePermissions.TIMESHEET_DISPUTE_CLOSE;

    @Autowired
    SystemRoles systemRoles;

    @Autowired
    CoreUserLifecycleJob coreDaily;

    @Override
    List<String> extraEssPermissions() {
        return List.of(AttendancePermissions.TIMESHEET_CONFIRM);
    }

    void setting(World w, TestUser owner, String key, String value) throws Exception {
        mvc.perform(put("/api/v1/core/settings/" + key).with(as(owner))
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"level":"LEGAL_ENTITY","legalEntityId":"%s","value":%s,"validFrom":"2020-01-01"}"""
                        .formatted(w.le(), value))).andExpect(status().isOk());
    }

    List<String> rolesHolding(UUID tenant, String permission) {
        return ADMIN.queryForList("""
                select r.code from core.role_permission rp join core.role r
                    on r.tenant_id = rp.tenant_id and r.id = rp.role_id
                 where r.tenant_id = ? and r.is_system and rp.permission_code = ? order by 1""",
                String.class, tenant, permission);
    }

    <T> T inTenant(UUID tenant, java.util.concurrent.Callable<T> op) throws Exception {
        return TenantContext.callWith(new TenantContext(tenant, null, "it", null, null), op);
    }

    @Test
    void theHrAdminSystemRoleClosesACommentOnlyDisputeAndTheClosureShowsWhoClosedIt() throws Exception {
        World w = world("att-r4-hr-close");
        TestUser owner = FIX.owner(w.tenant());
        calendar(w);
        UUID p1 = period(w, P1_START);
        recompute(w, w.e(), P1_START, P1_END);
        setting(w, owner, SignoffCatalogues.SETTING_CONFIRM_ENABLED, "true");
        setting(w, owner, SignoffCatalogues.SETTING_CONFIRM_WINDOW_DAYS, "0");

        // D-ta-r3-dev4-03: the template gives the permission to HR_ADMIN (and the owner), not to ESS / line managers
        inTenant(w.tenant(), systemRoles::syncSystemRoles);
        assertThat(rolesHolding(w.tenant(), CLOSE)).contains("HR_ADMIN", "TENANT_OWNER")
                .doesNotContain("ESS", "LINE_MANAGER", "FORMER_EMPLOYEE", "AUDITOR");
        assertThat(rolesHolding(w.tenant(), AttendancePermissions.TIMESHEET_VIEW)).contains("HR_ADMIN");

        // a tenant provisioned on template version 3 (before round 4): the daily Core job brings it up to date, once
        ADMIN.update("""
                delete from core.role_permission rp using core.role r
                 where r.tenant_id = rp.tenant_id and r.id = rp.role_id and r.tenant_id = ? and r.is_system
                   and rp.permission_code = ?""", w.tenant(), CLOSE);
        ADMIN.update("update core.role set template_version = 3 where tenant_id = ? and is_system", w.tenant());
        assertThat(rolesHolding(w.tenant(), CLOSE)).isEmpty();
        Map<String, Object> run = inTenant(w.tenant(), () -> coreDaily.runDaily(LocalDate.now()));
        assertThat(run.get("SYSTEM_ROLES")).isInstanceOf(Integer.class);
        assertThat((Integer) run.get("SYSTEM_ROLES")).isPositive();
        assertThat(rolesHolding(w.tenant(), CLOSE)).contains("HR_ADMIN", "TENANT_OWNER");
        assertThat(ADMIN.queryForList("select distinct template_version from core.role where tenant_id = ? and is_system",
                Integer.class, w.tenant())).containsExactly(SystemRoleService.TEMPLATE_VERSION);
        assertThat(inTenant(w.tenant(), () -> coreDaily.runDaily(LocalDate.now()))).containsEntry("SYSTEM_ROLES", 0);

        // a user with only the HR_ADMIN system role (tenant-wide)
        UUID hrRole = ADMIN.queryForObject("select id from core.role where tenant_id = ? and code = 'HR_ADMIN'",
                UUID.class, w.tenant());
        TestUser hr = FIX.user(w.tenant(), "hr-" + w.tenant().toString().substring(24) + "@test.local");
        ADMIN.update("update core.user_account set display_name = 'Phạm Thu HR' where tenant_id = ? and id = ?",
                w.tenant(), hr.userId());
        FIX.assign(hr, hrRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);

        // D-ta-r3-dev4-02: the employee disputes with a comment only; HR lists the answers and closes it
        postJson(w.ess(), "/me/timesheet-confirmations/" + p1, """
                {"action":"DISPUTE","comment":"Thiếu một ngày công"}""").andExpect(status().isOk());
        String list = body(mvc.perform(get(BASE + "/attendance-periods/" + p1 + "/confirmations").with(as(hr)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].status").value("DISPUTED"))
                .andExpect(jsonPath("$[0].disputeClosedAt").doesNotExist()));
        String id = com.jayway.jsonpath.JsonPath.read(list, "$[0].id");

        postJson(hr, "/timesheet-confirmations/" + id + "/close-dispute", "{\"reason\":\"\"}")
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("reason-required"));
        postJson(hr, "/timesheet-confirmations/" + id + "/close-dispute", """
                {"reason":"Đã đối chiếu dữ liệu máy chấm công"}""")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.disputeClosedAt").isNotEmpty())
                .andExpect(jsonPath("$.disputeCloseReason").value("Đã đối chiếu dữ liệu máy chấm công"))
                .andExpect(jsonPath("$.disputeClosedBy").value(hr.userId().toString()))
                .andExpect(jsonPath("$.disputeClosedByName").value("Phạm Thu HR"));
        mvc.perform(get(BASE + "/attendance-periods/" + p1 + "/confirmations").with(as(hr)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].disputeClosedAt").isNotEmpty())
                .andExpect(jsonPath("$[0].disputeCloseReason").value("Đã đối chiếu dữ liệu máy chấm công"))
                .andExpect(jsonPath("$[0].disputeClosedByName").value("Phạm Thu HR"));

        // a user without the permission (the manager of the unit) still cannot close one
        postJson(w.ess(), "/me/timesheet-confirmations/" + p1, """
                {"action":"DISPUTE","comment":"Vẫn thiếu"}""").andExpect(status().isOk());
        postJson(w.manager(), "/timesheet-confirmations/" + id + "/close-dispute", "{\"reason\":\"x\"}")
                .andExpect(status().isForbidden());
    }
}
