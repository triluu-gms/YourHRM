package vn.yourhrm.attendance;

import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import vn.yourhrm.attendance.internal.application.AttendanceLegalParameters;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.TestLegalParameters;

/** Annual overtime cap per legal entity, per person across legal entities, or both (BR-ATT-047). */
class OvertimeCapScopeIT extends PolicyOvertimeP2Support {

    @Test
    void annualCapScopeFollowsTheLegalParameter() throws Exception {
        World w = world("att-ot-cap-scope");
        TestLegalParameters.define(w.tenant(), AttendanceLegalParameters.OT_MAX_YEAR_HOURS, 3);
        var person = Ids.newId();
        Emp e1 = employee(w, person, w.le(), w.unit().id(), "STAFF");
        Emp e2 = employee(w, person, w.le2(), w.unit2().id(), "STAFF");

        // parameter missing = per legal entity (phase 1): 2 h in each legal entity is within each 3 h cap
        request(w, e1.employment(), "2027-03-01", "17:00", "19:00", PAPER).andExpect(status().isCreated())
                .andExpect(jsonPath("$[0].submitted").value(true));
        request(w, e2.employment(), "2027-03-01", "17:00", "19:00", PAPER).andExpect(status().isCreated())
                .andExpect(jsonPath("$[0].submitted").value(true));
        mvc.perform(get(BASE + "/employments/" + e2.employment() + "/overtime-caps").with(as(w.admin()))
                        .param("date", "2027-03-01"))
                .andExpect(jsonPath("$[*].kind").value(not(hasItem("PERSON_YEAR"))));

        // PERSON: 4 h already across both legal entities, 1 more hour exceeds the person's 3 h cap
        TestLegalParameters.define(w.tenant(), AttendanceLegalParameters.OT_ANNUAL_CAP_SCOPE, "PERSON");
        request(w, e2.employment(), "2027-03-02", "17:00", "18:00", PAPER).andExpect(status().isCreated())
                .andExpect(jsonPath("$[0].submitted").value(false))
                .andExpect(jsonPath("$[0].findings[*].code").value(hasItem("ot-cap-person-year-exceeded")))
                .andExpect(jsonPath("$[0].findings[*].code").value(not(hasItem("ot-cap-year-exceeded"))));
        mvc.perform(get(BASE + "/employments/" + e2.employment() + "/overtime-caps").with(as(w.admin()))
                        .param("date", "2027-03-01"))
                .andExpect(jsonPath("$[2].kind").value("PERSON_YEAR"))
                .andExpect(jsonPath("$[2].usedMin").value(240))
                .andExpect(jsonPath("$[2].level").value("EXCEEDED"));

        // an authorised override lets it through, as for the per-entity cap
        request(w, e2.employment(), "2027-03-03", "17:00", "18:00",
                PAPER + ",\"capOverrideReason\":\"Sự cố sản xuất\"").andExpect(status().isCreated())
                .andExpect(jsonPath("$[0].submitted").value(true));

        // BOTH: the per-entity cap is checked too (LE2: 2 h + 1 h overridden + 1 h > 3 h)
        TestLegalParameters.define(w.tenant(), AttendanceLegalParameters.OT_ANNUAL_CAP_SCOPE, "BOTH");
        request(w, e2.employment(), "2027-03-04", "17:00", "18:00", PAPER).andExpect(status().isCreated())
                .andExpect(jsonPath("$[0].findings[*].code").value(hasItem("ot-cap-person-year-exceeded")))
                .andExpect(jsonPath("$[0].findings[*].code").value(hasItem("ot-cap-year-exceeded")));

        // an unknown value refuses the check
        TestLegalParameters.define(w.tenant(), AttendanceLegalParameters.OT_ANNUAL_CAP_SCOPE, "GROUP");
        request(w, e1.employment(), "2027-03-05", "17:00", "18:00", PAPER).andExpect(status().isConflict());
    }
}
