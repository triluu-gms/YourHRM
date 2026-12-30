package vn.yourhrm.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Cap warnings shown on detected overtime drafts before anyone confirms them (D-ta-dev3-05, BR-ATT-043/045/046). */
class OvertimeCapWarningsIT extends PolicyOvertimeP2Support {

    @Test
    void detectedDraftShowsTheCapsItWouldBreakWithoutBlockingOrWriting() throws Exception {
        World w = world("att-ot-capwarn");
        Emp e = employee(w);
        UUID confirm = policySet(w, "OT_DETECTION", "CONFIRM", """
                {"mode":"CONFIRM","minBlockMin":30,"roundingMin":15}""");
        assign(w, "OT_DETECTION", confirm, "\"targetType\":\"LEGAL_ENTITY\",\"legalEntityId\":\"" + w.le() + "\"",
                "2026-01-01", null).andExpect(status().isCreated());

        // a lower daily limit for the test: 8 h shift + 17:00-19:30 detected (150 min) = 10.5 h > 10 h a day
        vn.yourhrm.support.TestLegalParameters.define(w.tenant(),
                vn.yourhrm.attendance.internal.application.AttendanceLegalParameters.OT_MAX_DAY_TOTAL_HOURS, 10);
        punch(w, e, MON, "08:00", "IN");
        punch(w, e, MON, "19:30", "OUT");
        recompute(w, e, MON, MON).andExpect(status().isOk());
        UUID draft = ADMIN.queryForObject("""
                select id from att.overtime_request where employment_id = ? and source = 'DETECTED'
                   and status = 'DRAFT'""", UUID.class, e.employment());

        mvc.perform(get(BASE + "/employments/" + e.employment() + "/overtime-requests/cap-warnings")
                        .with(as(w.admin())).param("from", MON.toString()).param("to", MON.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].requestId").value(draft.toString()))
                .andExpect(jsonPath("$[0].plannedMinutes").value(150))
                .andExpect(jsonPath("$[0].findings[0].code").value("ot-cap-day-exceeded"))
                // the consent finding of a draft is not a cap warning
                .andExpect(jsonPath("$[0].findings[?(@.code == 'consent-required')]").isEmpty());
        mvc.perform(get(BASE + "/overtime-requests/" + draft + "/cap-warnings").with(as(w.admin())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.findings[0].code").value("ot-cap-day-exceeded"));

        // read-only: the draft stays a draft and no cap ledger row is created
        assertThat(ADMIN.queryForObject("select status from att.overtime_request where id = ?", String.class, draft))
                .isEqualTo("DRAFT");
        assertThat(ADMIN.queryForObject("select count(*) from att.ot_cap_ledger where employment_id = ?",
                Integer.class, e.employment())).isZero();

        // a short day: nothing to warn about
        punch(w, e, MON.plusDays(1), "08:00", "IN");
        punch(w, e, MON.plusDays(1), "18:00", "OUT"); // 60 min: 9 h a day
        recompute(w, e, MON.plusDays(1), MON.plusDays(1)).andExpect(status().isOk());
        mvc.perform(get(BASE + "/employments/" + e.employment() + "/overtime-requests/cap-warnings")
                        .with(as(w.admin())).param("from", MON.plusDays(1).toString())
                        .param("to", MON.plusDays(1).toString()))
                .andExpect(jsonPath("$[0].wouldBlock").value(false))
                .andExpect(jsonPath("$[0].findings").isEmpty());
    }
}
