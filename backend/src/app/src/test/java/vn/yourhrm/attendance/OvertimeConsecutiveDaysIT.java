package vn.yourhrm.attendance;

import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import vn.yourhrm.attendance.internal.application.AttendanceLegalParameters;
import vn.yourhrm.support.TestLegalParameters;

/** Warning on overtime on too many consecutive days without time off (BR-ATT-051). */
class OvertimeConsecutiveDaysIT extends PolicyOvertimeP2Support {

    @Test
    void consecutiveOvertimeDaysAreWarned() throws Exception {
        World w = world("att-ot-streak");
        Emp a = employee(w);

        // parameter not defined: no warning
        request(w, a.employment(), "2027-04-05", "17:00", "18:00", PAPER).andExpect(status().isCreated())
                .andExpect(jsonPath("$[0].findings[*].code").value(not(hasItem("ot-consecutive-days"))));

        TestLegalParameters.define(w.tenant(), AttendanceLegalParameters.OT_MAX_CONSECUTIVE_DAYS, 2);
        request(w, a.employment(), "2027-04-06", "17:00", "18:00", PAPER).andExpect(status().isCreated())
                .andExpect(jsonPath("$[0].findings[*].code").value(not(hasItem("ot-consecutive-days"))));
        // the third day in a row is warned, but still submitted
        request(w, a.employment(), "2027-04-07", "17:00", "18:00", PAPER).andExpect(status().isCreated())
                .andExpect(jsonPath("$[0].submitted").value(true))
                .andExpect(jsonPath("$[0].findings[?(@.code == 'ot-consecutive-days')].data.days").value(hasItem(3)))
                .andExpect(jsonPath("$[0].findings[?(@.code == 'ot-consecutive-days')].severity")
                        .value(hasItem("WARN")));
        // a day without overtime breaks the run; filling a gap joins two runs
        request(w, a.employment(), "2027-04-09", "17:00", "18:00", PAPER).andExpect(status().isCreated())
                .andExpect(jsonPath("$[0].findings[*].code").value(not(hasItem("ot-consecutive-days"))));
        request(w, a.employment(), "2027-04-08", "17:00", "18:00", PAPER).andExpect(status().isCreated())
                .andExpect(jsonPath("$[0].findings[?(@.code == 'ot-consecutive-days')].data.days").value(hasItem(5)));
    }
}
