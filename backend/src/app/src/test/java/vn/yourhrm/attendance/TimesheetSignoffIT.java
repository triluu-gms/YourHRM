package vn.yourhrm.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.internal.application.signoff.SignoffCatalogues;

/**
 * BR-ATT-077: the employee confirms or disputes the monthly timesheet in ESS when the legal entity enables it, a
 * dispute files correction requests. BR-ATT-078: the manager signs off the unit's timesheets; when required, a unit
 * without sign-off blocks the close (waivable), a sign-off can be revoked with a reason until the close.
 */
class TimesheetSignoffIT extends TaPhase2Dev4Base {

    @Override
    List<String> extraAdminPermissions() {
        return List.of(AttendancePermissions.TIMESHEET_SIGNOFF);
    }

    @Override
    List<String> extraEssPermissions() {
        return List.of(AttendancePermissions.TIMESHEET_CONFIRM);
    }

    @Override
    List<String> extraManagerPermissions() {
        return List.of(AttendancePermissions.TIMESHEET_SIGNOFF);
    }

    vn.yourhrm.support.TestFixtures.TestUser owner;

    void setting(World w, String key, String value) throws Exception {
        if (owner == null) {
            owner = FIX.owner(w.tenant());
        }
        mvc.perform(put("/api/v1/core/settings/" + key).with(as(owner))
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"level":"LEGAL_ENTITY","legalEntityId":"%s","value":%s,"validFrom":"2020-01-01"}"""
                        .formatted(w.le(), value))).andExpect(status().isOk());
    }

    @Test
    void theEmployeeConfirmsOrDisputesAndTheManagerSignsOffBeforeTheClose() throws Exception {
        World w = world("att-p2-signoff");
        calendar(w);
        UUID p1 = period(w, P1_START);
        recompute(w, w.e(), P1_START, P1_END);

        // disabled by default
        postJson(w.ess(), "/me/timesheet-confirmations/" + p1, "{\"action\":\"CONFIRM\"}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("confirmation-disabled"));
        setting(w, SignoffCatalogues.SETTING_CONFIRM_ENABLED, "true");
        setting(w, SignoffCatalogues.SETTING_CONFIRM_WINDOW_DAYS, "0");

        mvc.perform(get(BASE + "/me/timesheet-confirmations").with(as(w.ess()))).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.periodId == '" + p1 + "')].open").value(true));
        postJson(w.ess(), "/me/timesheet-confirmations/" + p1, "{\"action\":\"CONFIRM\",\"comment\":\"Đúng\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.answer").value("CONFIRMED"));
        postJson(w.ess(), "/me/timesheet-confirmations/" + p1, "{\"action\":\"DISPUTE\"}")
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("dispute-details-required"));
        // the dispute opens a correction request of Monday
        String disputed = body(postJson(w.ess(), "/me/timesheet-confirmations/" + p1, """
                {"action":"DISPUTE","comment":"Thiếu giờ ra thứ Hai","disputes":[{"workDate":"%s",
                 "correctionType":"MISSING_PUNCH","requestedIn":"%s","requestedOut":"%s"}]}"""
                .formatted(MON, MON.atTime(8, 0).atZone(VN).toInstant(), MON.atTime(17, 0).atZone(VN).toInstant()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.answer").value("DISPUTED")));
        List<String> ids = JsonPath.read(disputed, "$.correctionIds");
        assertThat(ids).hasSize(1);
        assertThat(ADMIN.queryForObject("select status from att.timesheet_correction where id = ?::uuid",
                String.class, ids.getFirst())).isEqualTo("PENDING");
        mvc.perform(get(BASE + "/attendance-periods/" + p1 + "/confirmations").with(as(w.admin())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].status").value("DISPUTED"));

        // sign-off required: the unit without one blocks the close
        setting(w, SignoffCatalogues.SETTING_SIGNOFF_REQUIRED, "true");
        List<String> waiveButSignoff = new ArrayList<>(WAIVE_ALL);
        close(w, p1, waiveButSignoff).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("close-blocked"))
                .andExpect(jsonPath("$.items[?(@.code == 'SIGNOFF_MISSING')].count").value(1));

        mvc.perform(get(BASE + "/attendance-periods/" + p1 + "/signoffs").with(as(w.manager())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.required").value(true))
                .andExpect(jsonPath("$.units.length()").value(1))
                .andExpect(jsonPath("$.units[0].disputed").value(1))
                .andExpect(jsonPath("$.units[0].openRequests").value(1))
                .andExpect(jsonPath("$.units[0].openDisputes").value(1));
        // D-ta-dev4-09 (round 2): no sign-off while the dispute's correction request is pending
        postJson(w.manager(), "/attendance-periods/" + p1 + "/signoffs", """
                {"orgUnitId":"%s"}""".formatted(w.unit().id())).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("open-disputes")).andExpect(jsonPath("$.openDisputes").value(1));
        // the correction request is decided (T&A administrator, ATT_CORRECTION approver)
        UUID task = ADMIN.queryForObject("""
                select t.id from core.workflow_task t
                  join core.workflow_instance i on i.tenant_id = t.tenant_id and i.id = t.workflow_instance_id
                 where i.subject_id = ?::uuid and t.status = 'PENDING'""", UUID.class, ids.getFirst());
        mvc.perform(post("/api/v1/core/workflow/tasks/" + task + "/actions").with(as(w.admin()))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"action\":\"APPROVE\",\"comment\":\"ok\"}"))
                .andExpect(status().isNoContent());
        mvc.perform(get(BASE + "/attendance-periods/" + p1 + "/signoffs").with(as(w.manager())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.units[0].openDisputes").value(0));
        String signed = body(postJson(w.manager(), "/attendance-periods/" + p1 + "/signoffs", """
                {"orgUnitId":"%s","comment":"Đã rà soát"}""".formatted(w.unit().id())).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SIGNED")).andExpect(jsonPath("$.openRequests").value(0)));
        String signoffId = JsonPath.read(signed, "$.id");
        postJson(w.manager(), "/timesheet-signoffs/" + signoffId + "/revoke", "{}")
                .andExpect(status().isUnprocessableEntity());
        postJson(w.manager(), "/timesheet-signoffs/" + signoffId + "/revoke", "{\"reason\":\"Có điều chỉnh\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("REVOKED"));
        close(w, p1, waiveButSignoff).andExpect(status().isUnprocessableEntity());
        postJson(w.manager(), "/attendance-periods/" + p1 + "/signoffs", """
                {"orgUnitId":"%s"}""".formatted(w.unit().id())).andExpect(status().isOk());
        // the ESS user may not sign off
        postJson(w.ess(), "/attendance-periods/" + p1 + "/signoffs", """
                {"orgUnitId":"%s"}""".formatted(w.unit().id())).andExpect(status().isForbidden());

        close(w, p1, waiveButSignoff).andExpect(status().isCreated());
        // closed: no more answers or sign-offs
        postJson(w.ess(), "/me/timesheet-confirmations/" + p1, "{\"action\":\"CONFIRM\"}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("confirmation-window-closed"));
        postJson(w.manager(), "/timesheet-signoffs/" + signoffId + "/revoke", "{\"reason\":\"x\"}")
                .andExpect(status().isConflict());
    }
}
