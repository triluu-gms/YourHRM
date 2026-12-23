package vn.yourhrm.people;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.sql.Date;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.domain.discipline.LiabilityRules;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestLegalParameters;

/**
 * Material liability with instalments and the deduction-cap warning (BR-PPL-083) and rewards to payroll with
 * approval and amount masking (BR-PPL-085).
 */
class LiabilityRewardIT extends SeparationTestBase {

    @BeforeAll
    static void cap() {
        TestLegalParameters.define(LiabilityRules.CAP_KEY, 30);
    }

    @Test
    void aLiabilityPlanIsCheckedApprovedAndSentToPayroll() throws Exception {
        World w = world("liab-flow");
        UUID emp = w.emp().employmentId();
        ADMIN.update("""
                insert into hr.salary_record (tenant_id, id, employment_id, pay_basis, base_salary_amount, action_code,
                       valid_from) values (?, ?, ?, 'GROSS', 10000000, 'HIRE', ?)""",
                w.tenant(), Ids.newId(), emp, Date.valueOf(HIRED));
        String base = "{\"employmentId\":\"" + emp + "\",\"incidentDate\":\"" + LocalDate.now().minusDays(5)
                + "\",\"description\":\"Làm hỏng máy in\",\"damageAmount\":7000000,\"firstPayMonth\":\""
                + LocalDate.now().plusMonths(1).withDayOfMonth(1) + "\",";
        postJson(w.hr(), "/api/v1/people/liabilities", base + "\"compensationAmount\":8000000,\"monthlyAmount\":1}")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("compensation-above-damage"));
        String created = body(postJson(w.hr(), "/api/v1/people/liabilities",
                base + "\"compensationAmount\":7000000,\"monthlyAmount\":3500000}")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.instalmentCount").value(2))
                .andExpect(jsonPath("$.capAmount").value(3000000))
                .andExpect(jsonPath("$.capWarning").value(true)));
        String id = JsonPath.read(created, "$.id");
        postJson(w.hr(), "/api/v1/people/liabilities/" + id + "/submit", "{\"version\":0}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PENDING_APPROVAL"));
        decide(w.approver(), UUID.fromString(id), "APPROVE");
        mvc.perform(get("/api/v1/people/liabilities/" + id).with(as(w.hr())))
                .andExpect(jsonPath("$.status").value("APPROVED")).andExpect(jsonPath("$.decisionNo").isNotEmpty())
                .andExpect(jsonPath("$.plan.length()").value(2));
        List<java.util.Map<String, Object>> ev = events(w.tenant(), "people.MaterialLiabilityDecided");
        assertThat(ev).hasSize(1);
        assertThat((String) ev.getFirst().get("payload")).contains("\"monthlyAmount\":3500000")
                .doesNotContain("máy in");
    }

    @Test
    void aCashRewardIsApprovedPublishedAndItsAmountMasked() throws Exception {
        World w = world("reward-flow");
        UUID emp = w.emp().employmentId();
        postJson(w.hr(), "/api/v1/people/rewards", "{\"employmentId\":\"" + emp + "\",\"rewardType\":\"CASH\","
                + "\"title\":\"Lao động xuất sắc\"}").andExpect(status().isBadRequest());
        String month = LocalDate.now().plusMonths(1).withDayOfMonth(1).toString();
        String id = JsonPath.read(body(postJson(w.hr(), "/api/v1/people/rewards", "{\"employmentId\":\"" + emp
                + "\",\"rewardType\":\"CASH\",\"title\":\"Lao động xuất sắc\",\"amount\":2000000,"
                + "\"targetPayMonth\":\"" + month + "\",\"componentCode\":\"BONUS_REWARD\"}")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.amount").value(2000000))), "$.id");
        postJson(w.hr(), "/api/v1/people/rewards/" + id + "/submit", "{\"version\":0}")
                .andExpect(status().isOk());
        decide(w.approver(), UUID.fromString(id), "APPROVE");
        var ev = events(w.tenant(), "people.RewardApproved");
        assertThat(ev).hasSize(1);
        assertThat((String) ev.getFirst().get("payload")).contains("\"payable\":true", "\"taxable\":true",
                "\"componentCode\":\"BONUS_REWARD\"", "\"targetPayMonth\":\"" + month + "\"");

        // a viewer without hr.compensation.view sees the reward, not its amount
        UUID role = FIX.role(w.tenant(), "REWARD_VIEWER", false, PeoplePermissions.REWARD_VIEW);
        var viewer = FIX.user(w.tenant(), "rv-" + Ids.newId().toString().substring(28) + "@test.local");
        FIX.assign(viewer, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        mvc.perform(get("/api/v1/people/employments/" + emp + "/rewards").with(as(viewer)))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].status").value("APPROVED"))
                .andExpect(jsonPath("$[0].amount").isEmpty()).andExpect(jsonPath("$[0].amountMasked").value(true));
    }
}
