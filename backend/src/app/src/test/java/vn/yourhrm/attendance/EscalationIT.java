package vn.yourhrm.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.internal.application.signoff.SignoffCatalogues;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * BR-ATT-084: requests still pending for N days when the attendance period's close deadline is near are escalated
 * through Core's workflow (next manager above the approver), once per period, and logged.
 */
class EscalationIT extends TaPhase2Dev4Base {

    @Override
    List<String> extraAdminPermissions() {
        return List.of(AttendancePermissions.ESCALATION_RUN);
    }

    TestUser owner;

    void setting(World w, String key, String value) throws Exception {
        if (owner == null) {
            owner = FIX.owner(w.tenant());
        }
        mvc.perform(put("/api/v1/core/settings/" + key).with(as(owner)).contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"level":"LEGAL_ENTITY","legalEntityId":"%s","value":%s,"validFrom":"2020-01-01"}"""
                        .formatted(w.le(), value))).andExpect(status().isOk());
    }

    @Test
    void requestsPendingBeforeTheCloseAreEscalatedOnce() throws Exception {
        World w = world("att-p2-escalation");
        calendar(w);
        UUID p1 = period(w, P1_START);
        // a senior manager above the unit
        TestFixtures.OrgUnit top = FIX.orgUnit(w.tenant(), "U0", null, w.le(), null, TestFixtures.EPOCH, null);
        TestUser senior = FIX.user(w.tenant(), "senior-" + w.tenant().toString().substring(24) + "@test.local");
        ADMIN.update("update core.org_unit_version set manager_user_id = ? where tenant_id = ? and org_unit_id = ?",
                senior.userId(), w.tenant(), top.id());
        ADMIN.update("""
                update core.org_unit_version set parent_id = ?, path = text2ltree(? || '.' || ?)
                 where tenant_id = ? and org_unit_id = ?""", top.id(), top.path(),
                w.unit().id().toString().replace("-", ""), w.tenant(), w.unit().id());

        UUID old = leave(w, w.ess(), """
                {"leaveTypeCode":"UNPAID_AGREED","startDate":"%s"}""".formatted(MON));
        ADMIN.update("update att.leave_request set created_at = now() - interval '5 days' where id = ?", old);
        UUID fresh = leave(w, w.ess(), """
                {"leaveTypeCode":"UNPAID_AGREED","startDate":"%s"}""".formatted(MON.plusDays(2)));

        // off by default
        postJson(w.admin(), "/escalations/run", "{}").andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
        setting(w, SignoffCatalogues.SETTING_ESCALATE_DAYS_BEFORE_CLOSE, "3");
        setting(w, SignoffCatalogues.SETTING_ESCALATE_MIN_PENDING_DAYS, "2");

        String onP1 = "$[?(@.periodId == '" + p1 + "')]";
        postJson(w.admin(), "/escalations/run", "{\"legalEntityId\":\"%s\"}".formatted(w.le()))
                // the current period P2 is also in the window in the last days of a month: look at P1 only
                .andExpect(status().isOk()).andExpect(jsonPath(onP1 + ".candidates").value(1))
                .andExpect(jsonPath(onP1 + ".escalated").value(1))
                .andExpect(jsonPath(onP1 + ".tasksMoved").value(1));
        assertThat(assignee(old)).isEqualTo(senior.userId());
        assertThat(assignee(fresh)).isEqualTo(w.manager().userId());
        // once per period
        postJson(w.admin(), "/escalations/run", "{}").andExpect(status().isOk())
                .andExpect(jsonPath(onP1 + ".escalated").value(0));
        mvc.perform(get(BASE + "/attendance-periods/" + p1 + "/escalations").with(as(w.admin())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].subjectKind").value("LEAVE"))
                .andExpect(jsonPath("$[0].subjectId").value(old.toString()))
                .andExpect(jsonPath("$[0].triggeredBy").value("MANUAL"));

        // the senior manager decides the escalated request
        UUID task = ADMIN.queryForObject("""
                select t.id from core.workflow_task t join core.workflow_instance i
                    on i.tenant_id = t.tenant_id and i.id = t.workflow_instance_id
                 where i.subject_id = ? and t.status = 'PENDING'""", UUID.class, old);
        mvc.perform(post("/api/v1/core/workflow/tasks/" + task + "/actions").with(as(senior))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"action\":\"APPROVE\",\"comment\":\"ok\"}"))
                .andExpect(status().isNoContent());
        assertThat(ADMIN.queryForObject("select status from att.leave_request where id = ?", String.class, old))
                .isEqualTo("APPROVED");
        // the ESS user may not run it
        postJson(w.ess(), "/escalations/run", "{}").andExpect(status().isForbidden());
    }

    UUID assignee(UUID subject) {
        return ADMIN.queryForObject("""
                select t.assignee_user_id from core.workflow_task t join core.workflow_instance i
                    on i.tenant_id = t.tenant_id and i.id = t.workflow_instance_id
                 where i.subject_id = ? and t.status = 'PENDING'""", UUID.class, subject);
    }
}
