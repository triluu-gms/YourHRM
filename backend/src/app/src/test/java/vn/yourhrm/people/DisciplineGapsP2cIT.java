package vn.yourhrm.people;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.domain.discipline.DisciplineRules;
import vn.yourhrm.people.internal.domain.discipline.LiabilityRules;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.time.BusinessClock;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;
import vn.yourhrm.support.TestLegalParameters;

/**
 * P2C Dev8: the People backend gaps found while building the P2 screens (report 2026-12-29-p2c-dev2 §2) - tenant-wide
 * lists of work suspensions and material liabilities (BR-PPL-082/083), the cancellation reason of a suspension, the
 * hearing minutes upload and the CLOSED state of a discipline case (BR-PPL-080).
 */
class DisciplineGapsP2cIT extends SeparationTestBase {

    @Autowired
    BusinessClock clock;

    @BeforeAll
    static void rules() {
        TestLegalParameters.define(DisciplineRules.LEGAL_KEY, Map.of(
                "months", Map.of("GENERAL", 6, "FINANCE_ASSET_SECRET", 12),
                "extension_days", 60,
                "max_extend_raise_months", 6,
                "expunge_months", Map.of("REPRIMAND", 3, "EXTEND_RAISE", 6, "DEMOTION", 36),
                "max_days", Map.of("STANDARD", 15, "SPECIAL", 90),
                "advance_pct", 50));
        TestLegalParameters.define(LiabilityRules.CAP_KEY, 30);
    }

    private String suspend(World w, LocalDate from, LocalDate to) throws Exception {
        return body(postJson(w.hr(), "/api/v1/people/work-suspensions", "{\"employmentId\":\""
                + w.emp().employmentId() + "\",\"fromDate\":\"" + from + "\",\"toDate\":\"" + to
                + "\",\"reason\":\"Xác minh thất thoát\"}").andExpect(status().isCreated()));
    }

    private String liability(World w) throws Exception {
        return body(postJson(w.hr(), "/api/v1/people/liabilities", "{\"employmentId\":\"" + w.emp().employmentId()
                + "\",\"incidentDate\":\"" + clock.today().minusDays(5) + "\",\"description\":\"Làm hỏng máy in\","
                + "\"damageAmount\":7000000,\"compensationAmount\":6000000,\"monthlyAmount\":3000000,"
                + "\"firstPayMonth\":\"" + clock.today().plusMonths(1).withDayOfMonth(1) + "\"}")
                .andExpect(status().isCreated()));
    }

    /** A user holding {@code permission} on one org unit only. */
    private TestUser scoped(World w, String permission, UUID orgUnit) {
        UUID role = FIX.role(w.tenant(), "SCOPED_" + Ids.newId().toString().substring(28), false, permission);
        TestUser u = FIX.user(w.tenant(), "sc-" + Ids.newId().toString().substring(28) + "@test.local");
        FIX.assign(u, role, "ORG_UNIT", List.of(orgUnit), true, TestFixtures.EPOCH, null);
        return u;
    }

    @Test
    void suspensionsAndLiabilitiesAreListedTenantWideInScope() throws Exception {
        World w = world("gap1-lists");
        LocalDate today = clock.today();
        suspend(w, today, today.plusDays(4));
        liability(w);

        mvc.perform(get("/api/v1/people/work-suspensions").with(as(w.hr())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].employeeNo").value(employeeNo(w)))
                .andExpect(jsonPath("$.items[0].employeeName").isNotEmpty())
                .andExpect(jsonPath("$.items[0].status").value("ACTIVE"));
        mvc.perform(get("/api/v1/people/work-suspensions").param("status", "ENDED").with(as(w.hr())))
                .andExpect(jsonPath("$.total").value(0));
        mvc.perform(get("/api/v1/people/work-suspensions").param("status", "BOGUS").with(as(w.hr())))
                .andExpect(status().isUnprocessableContent());
        mvc.perform(get("/api/v1/people/work-suspensions").param("q", employeeNo(w)).with(as(w.hr())))
                .andExpect(jsonPath("$.total").value(1));
        mvc.perform(get("/api/v1/people/work-suspensions").param("q", "ZZZ-nobody").with(as(w.hr())))
                .andExpect(jsonPath("$.total").value(0));

        mvc.perform(get("/api/v1/people/liabilities").param("status", "DRAFT").param("size", "10")
                        .with(as(w.hr())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.size").value(10))
                .andExpect(jsonPath("$.items[0].employeeNo").value(employeeNo(w)))
                .andExpect(jsonPath("$.items[0].plan.length()").value(2));
        mvc.perform(get("/api/v1/people/liabilities").param("from", today.toString()).with(as(w.hr())))
                .andExpect(jsonPath("$.total").value(0));

        // data scope: a viewer of another org unit sees nothing; of the employee's unit, the rows
        var other = FIX.orgUnit(w.tenant(), "OTHER", null, w.le(), null, TestFixtures.EPOCH, null);
        TestUser outsider = scoped(w, PeoplePermissions.DISCIPLINE_VIEW, other.id());
        mvc.perform(get("/api/v1/people/work-suspensions").with(as(outsider)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
        TestUser insider = scoped(w, PeoplePermissions.LIABILITY_VIEW, w.unit().id());
        mvc.perform(get("/api/v1/people/liabilities").with(as(insider)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1));
        mvc.perform(get("/api/v1/people/liabilities").with(as(outsider))).andExpect(status().isForbidden());
    }

    static String employeeNo(World w) {
        return ADMIN.queryForObject("select employee_no from hr.employment where id = ?", String.class,
                w.emp().employmentId());
    }

    static String id(String json) {
        return JsonPath.read(json, "$.id");
    }
}
