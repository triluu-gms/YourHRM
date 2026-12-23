package vn.yourhrm.attendance;

import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import vn.yourhrm.attendance.internal.application.leave.SiSickLeaveTracker;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.TestLegalParameters;

/**
 * BR-ATT-064: SI sick days used in the calendar year against the SI entitlement by years of contribution (Payroll's
 * history) — information and a warning on the request, never a block.
 */
class SiSickLeaveIT extends TaPhase2Dev4Base {

    @Test
    void sickDaysAreTrackedAgainstTheEntitlementAndWarnedNeverBlocked() throws Exception {
        World w = world("att-p2-si-sick");
        ADMIN.update("""
                update att.leave_type set requires_attachment = false, requires_si_claim_data = false
                 where tenant_id = ? and code = 'SICK'""", w.tenant());
        TestLegalParameters.define(w.tenant(), SiSickLeaveTracker.PARAM, Map.of(
                "normal", List.of(Map.of("minYears", 0, "days", 5), Map.of("minYears", 15, "days", 6),
                        Map.of("minYears", 30, "days", 8)),
                "hazardous", List.of(Map.of("minYears", 0, "days", 40), Map.of("minYears", 15, "days", 50),
                        Map.of("minYears", 30, "days", 70))));
        int year = MON.getYear();
        UUID sick = leave(w, w.ess(), """
                {"leaveTypeCode":"SICK","startDate":"%s","endDate":"%s"}""".formatted(MON, MON.plusDays(2)));
        approve(w, sick);

        // no contribution history yet: the entitlement is unknown, the days are counted
        mvc.perform(get(BASE + "/employments/" + w.e() + "/si-sick-usage").param("year", String.valueOf(year))
                        .with(as(w.admin())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.usedDays").value(3))
                .andExpect(jsonPath("$.status").value("UNKNOWN"))
                .andExpect(jsonPath("$.requests[0].requestId").value(sick.toString()));

        // 16 years of BHXH from Payroll's history: the 15-year tier (6 days in this test's parameter)
        UUID job = Ids.newId();
        ADMIN.update("""
                insert into pay.si_contribution (tenant_id, employment_id, person_id, legal_entity_id,
                       contribution_month, insurance_type, source, status, import_job_id)
                select ?, ?, ?, ?, m::date, 'SI', 'OPENING', 'CONTRIBUTE', ?
                  from generate_series(date_trunc('month', current_date) - interval '192 months',
                                       date_trunc('month', current_date) - interval '1 month', interval '1 month') m""",
                w.tenant(), w.e(), w.emp().personId(), w.le(), job);
        mvc.perform(get(BASE + "/me/si-sick-usage").param("year", String.valueOf(year)).with(as(w.ess())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.entitlementDays").value(6))
                .andExpect(jsonPath("$.remainingDays").value(3)).andExpect(jsonPath("$.status").value("OK"));

        // a request that passes the entitlement is accepted with a warning
        postJson(w.ess(), "/employments/" + w.e() + "/leave-requests/preview", """
                {"leaveTypeCode":"SICK","startDate":"%s","endDate":"%s"}""".formatted(MON.plusDays(7),
                MON.plusDays(10)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.warnings", hasItem("si-sick-entitlement-exceeded " + year)));
        // the line manager without the balance view permission cannot read it
        mvc.perform(get(BASE + "/employments/" + w.e() + "/si-sick-usage").with(as(w.manager())))
                .andExpect(status().isForbidden());
    }
}
