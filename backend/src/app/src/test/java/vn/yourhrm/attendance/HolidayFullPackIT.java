package vn.yourhrm.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * P2C Dev3 (BR-ATT-002): the full VN holiday pack 2026-2030 generated as drafts of a tenant calendar (11 days a year,
 * every line [verify-legal]) and applied year by year after review. Fixed years, independent of today's date.
 */
class HolidayFullPackIT extends IntegrationTest {

    static final String BASE = "/api/v1/attendance";

    ResultActions postJson(TestUser u, String path, String json) throws Exception {
        return mvc.perform(post(BASE + path).with(as(u)).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    @Test
    void theFullPackOfFiveYearsIsDraftedThenAppliedYearByYear() throws Exception {
        UUID tenant = FIX.tenant("att-holiday-pack");
        List<String> perms = new ArrayList<>(FIX.allCorePermissions());
        perms.addAll(List.of(AttendancePermissions.HOLIDAY_CALENDAR_VIEW,
                AttendancePermissions.HOLIDAY_CALENDAR_UPDATE));
        UUID role = FIX.role(tenant, "TA_ADMIN", false, perms.toArray(String[]::new));
        TestUser admin = FIX.user(tenant, "ta-" + tenant.toString().substring(24) + "@test.local");
        FIX.assign(admin, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        UUID cal = UUID.fromString(JsonPath.read(postJson(admin, "/holiday-calendars", """
                {"code":"VN-FULL","nameVi":"Lịch ngày lễ VN"}""").andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString(), "$.id"));
        String base = "/holiday-calendars/" + cal + "/lunar-drafts";

        // an open lunar-only draft of 2028 exists: the range skips that year
        postJson(admin, base, "{\"year\":2028}").andExpect(status().isCreated())
                .andExpect(jsonPath("$.generator").value("LUNAR_VN")).andExpect(jsonPath("$.lines", hasSize(6)));
        String range = postJson(admin, base + "/range", """
                {"fromYear":2026,"toYear":2030,"fullPack":true}""").andExpect(status().isCreated())
                .andExpect(jsonPath("$.drafts", hasSize(4))).andExpect(jsonPath("$.skippedYears[0]").value(2028))
                .andExpect(jsonPath("$.drafts[0].generator").value("VN_PACK"))
                .andExpect(jsonPath("$.drafts[0].lines", hasSize(11)))
                .andExpect(jsonPath("$.drafts[0].lines[0].holidayCode").value("NEW_YEAR"))
                .andExpect(jsonPath("$.drafts[0].lines[0].lunarMonth").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.drafts[3].lines[1].holidayDate").value("2030-02-01"))
                .andReturn().getResponse().getContentAsString();
        postJson(admin, base + "/range", "{\"fromYear\":2026,\"toYear\":2040}")
                .andExpect(status().isUnprocessableContent());
        // nothing is a holiday before an apply
        assertThat(ADMIN.queryForObject("select count(*) from att.holiday_date where tenant_id = ?", Integer.class,
                tenant)).isZero();

        String d2027 = JsonPath.read(range, "$.drafts[1].id");
        postJson(admin, base + "/" + d2027 + "/apply", "{\"version\":0,\"note\":\"Đối chiếu thông báo 2027\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.added", hasSize(11)));
        assertThat(ADMIN.queryForList("""
                select holiday_date::text || ' ' || holiday_code from att.holiday_date where tenant_id = ?
                 order by holiday_date""", String.class, tenant)).containsExactly("2027-01-01 NEW_YEAR",
                "2027-02-05 TET_AL", "2027-02-06 TET_AL", "2027-02-07 TET_AL", "2027-02-08 TET_AL",
                "2027-02-09 TET_AL", "2027-04-16 HUNG_KINGS", "2027-04-30 REUNIFICATION", "2027-05-01 LABOUR",
                "2027-09-02 NATIONAL_DAY", "2027-09-03 NATIONAL_DAY");
        assertThat(ADMIN.queryForList("select distinct legal_ref like '%[verify-legal]%' from att.holiday_date"
                + " where tenant_id = ?", Boolean.class, tenant)).containsExactly(true);
    }
}
