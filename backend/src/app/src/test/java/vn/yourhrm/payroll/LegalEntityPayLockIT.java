package vn.yourhrm.payroll;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * US-PAY-025 (BR-PAY-087, IF-PAY-P-20): the lock status of a legal entity is the latest period of any of its pay
 * groups with an APPROVED / PAID / CLOSED run; an unlocked run is reported as unlocking; scope per legal entity.
 */
class LegalEntityPayLockIT extends IntegrationTest {

    UUID group(TestUser admin, UUID le, String code) throws Exception {
        return UUID.fromString(JsonPath.read(mvc.perform(post("/api/v1/payroll/pay-groups").with(as(admin))
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"code":"%s","nameVi":"Nhóm %s","legalEntityId":"%s","payDay":5,"payDayMonthOffset":1,
                         "stdDayMethod":"FIXED_DAYS","stdDayValue":26}""".formatted(code, code, le)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id"));
    }

    @Test
    void lockedThroughTheLatestApprovedPeriodOfAnyGroup() throws Exception {
        UUID tenant = FIX.tenant("pay-le-lock");
        String suffix = tenant.toString().substring(24);
        UUID le = FIX.legalEntity(tenant, "LE1");
        UUID otherLe = FIX.legalEntity(tenant, "LE2");
        UUID role = FIX.role(tenant, "PAY_LOCK", false, PayrollPermissions.PAYGROUP_VIEW,
                PayrollPermissions.PAYGROUP_UPDATE);
        TestUser admin = FIX.user(tenant, "lock-admin-" + suffix + "@test.local");
        TestUser other = FIX.user(tenant, "lock-other-" + suffix + "@test.local");
        FIX.assign(admin, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        FIX.assign(other, role, "LEGAL_ENTITY", List.of(otherLe), true, TestFixtures.EPOCH, null);
        String path = "/api/v1/payroll/legal-entities/" + le + "/lock-status";

        UUID office = group(admin, le, "VP");
        UUID factory = group(admin, le, "NM");
        mvc.perform(get(path).param("asOf", "2027-01-15").with(as(admin))).andExpect(status().isOk())
                .andExpect(jsonPath("$.locked").value(false)).andExpect(jsonPath("$.lockedThrough").isEmpty())
                .andExpect(jsonPath("$.groups.length()").value(2));

        RunFixtures.run(ADMIN, tenant, office, period(tenant, office, 1), le, "CLOSED");
        RunFixtures.run(ADMIN, tenant, office, period(tenant, office, 2), le, "PAID");
        RunFixtures.run(ADMIN, tenant, office, period(tenant, office, 3), le, "UNLOCKED");
        RunFixtures.run(ADMIN, tenant, factory, period(tenant, factory, 1), le, "APPROVED");
        RunFixtures.run(ADMIN, tenant, factory, period(tenant, factory, 2), le, "SUBMITTED");

        mvc.perform(get(path).param("asOf", "2027-02-15").with(as(admin))).andExpect(status().isOk())
                .andExpect(jsonPath("$.lockedThrough").value("2027-02-28"))
                .andExpect(jsonPath("$.locked").value(true)).andExpect(jsonPath("$.unlocking").value(true))
                .andExpect(jsonPath("$.groups[?(@.payGroupCode == 'VP')].lockedStatus").value("PAID"))
                .andExpect(jsonPath("$.groups[?(@.payGroupCode == 'VP')].unlockingFrom").value("2027-03-01"))
                .andExpect(jsonPath("$.groups[?(@.payGroupCode == 'NM')].lockedThrough").value("2027-01-31"))
                .andExpect(jsonPath("$.groups[?(@.payGroupCode == 'NM')].unlocking").value(false));
        mvc.perform(get(path).param("asOf", "2027-03-01").with(as(admin))).andExpect(status().isOk())
                .andExpect(jsonPath("$.locked").value(false));
        mvc.perform(get(path).param("asOf", "2027-02-15").with(as(other))).andExpect(status().isNotFound());
    }

    UUID period(UUID tenant, UUID group, int month) {
        LocalDate start = LocalDate.of(2027, month, 1);
        return RunFixtures.period(ADMIN, tenant, group, start, start.withDayOfMonth(start.lengthOfMonth()));
    }
}
