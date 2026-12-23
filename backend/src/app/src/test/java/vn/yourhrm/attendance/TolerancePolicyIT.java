package vn.yourhrm.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Late / early tolerance by effective-dated policy (BR-ATT-034, 083) in daily processing. */
class TolerancePolicyIT extends PolicyOvertimeP2Support {

    @Test
    void theToleranceInForceCountsLateAndEarlyMinutes() throws Exception {
        World w = world("att-tolerance");
        Emp e = employee(w);
        LocalDate tue = MON.plusDays(1);
        LocalDate wed = MON.plusDays(2);
        LocalDate thu = MON.plusDays(3);
        punch(w, e, MON, "08:07", "IN");
        punch(w, e, MON, "17:00", "OUT");
        punch(w, e, tue, "08:00", "IN");
        punch(w, e, tue, "16:50", "OUT");
        punch(w, e, wed, "08:45", "IN");
        punch(w, e, wed, "17:00", "OUT");
        punch(w, e, thu, "08:20", "IN");
        punch(w, e, thu, "17:00", "OUT");

        // phase-1 rule (the shift's grace, 0 here): every minute counts
        recompute(w, e, MON, thu).andExpect(status().isOk());
        assertThat(day(e, MON)).containsEntry("late_min", 7);
        assertThat(day(e, tue)).containsEntry("early_min", 10);

        // LE policy: 5 min grace, then only the excess; early departures counted in started blocks of 15 min
        assign(w, "TOLERANCE", policySet(w, "TOLERANCE", "LE_STD", """
                {"late":{"graceMin":5,"mode":"MINUTES","deductGrace":false},
                 "early":{"graceMin":0,"mode":"BLOCK","blockMin":15}}"""),
                "\"targetType\":\"LEGAL_ENTITY\",\"legalEntityId\":\"" + w.le() + "\"", MON.toString(), null)
                .andExpect(status().isCreated());
        // from Wednesday this employee: more than 30 min late is half a day of absence
        assign(w, "TOLERANCE", policySet(w, "TOLERANCE", "HALF", """
                {"late":{"graceMin":5,"mode":"HALF_DAY","halfDayAfterMin":30},"early":{"graceMin":5}}"""),
                "\"targetType\":\"EMPLOYMENT\",\"employmentId\":\"" + e.employment() + "\"", wed.toString(), null)
                .andExpect(status().isCreated());

        // the policy is part of the inputs: the days are recomputed
        recompute(w, e, MON, thu).andExpect(status().isOk());
        Map<String, Object> mon = day(e, MON);
        assertThat(mon).containsEntry("late_min", 2).containsEntry("calc_version", 2);
        assertThat(mon.get("exceptions").toString()).contains("LATE");
        assertThat(day(e, tue)).containsEntry("early_min", 15);
        Map<String, Object> half = day(e, wed);
        assertThat(half).containsEntry("late_min", 0).containsEntry("day_status", "PARTIAL");
        assertThat(half.get("codes").toString()).contains("\"X\"").contains("\"V\"");
        assertThat(half.get("exceptions").toString()).contains("LATE_HALF_DAY");
        assertThat(((java.math.BigDecimal) half.get("day_value"))).isEqualByComparingTo("0.5");
        assertThat(day(e, thu)).containsEntry("late_min", 20);

        // unchanged inputs: nothing is rewritten
        recompute(w, e, MON, thu).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                .jsonPath("$.written").value(0));
    }
}
