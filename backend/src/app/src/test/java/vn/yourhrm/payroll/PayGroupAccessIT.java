package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * US-PAY-109 (BR-PAY-120) through the REST API: the data scope of payroll is the legal entity of the RBAC grant and,
 * for a confidential pay group, the list of its named users. Outside either the run, its results, bank files and GL
 * journals look unknown (404); only a holder of {@code pay.paygroup.confidential} marks a group confidential (and
 * becomes its first named user) and keeps the list.
 */
class PayGroupAccessIT extends PayoutTestBase {

    @Test
    void confidentialGroupIsVisibleOnlyToNamedUsersInScope() throws Exception {
        World w = world("pay-group-access");
        List<String> perms = new ArrayList<>(List.of(PAY_PERMS));
        perms.add(PayrollPermissions.PAYGROUP_CONFIDENTIAL);
        perms.add(PayrollPermissions.RUN_UPDATE);
        UUID keeperRole = FIX.role(w.tenant(), "PAY_CONF", false, perms.toArray(String[]::new));
        TestUser keeper = FIX.user(w.tenant(), "payout-keeper-" + w.suffix() + "@test.local");
        FIX.assign(keeper, keeperRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        // LE2-scoped user with the confidential permission: named, but still outside the legal entity
        FIX.assign(w.otherLe(), keeperRole, "LEGAL_ENTITY", List.of(w.le2()), true, TestFixtures.EPOCH, null);

        String run = "/api/v1/payroll/runs/" + w.run();
        String access = "/api/v1/payroll/pay-groups/" + w.group() + "/access";
        mvc.perform(get(run).with(as(w.pay()))).andExpect(status().isOk());
        mvc.perform(get(run).with(as(w.otherLe()))).andExpect(status().isNotFound());

        // marking confidential needs pay.paygroup.confidential
        String body = """
                {"code":"EXEC","nameVi":"Ban điều hành","legalEntityId":"%s","payDay":5,"stdDayMethod":"FIXED_DAYS",
                 "stdDayValue":26,"confidential":true}""".formatted(w.le());
        postJson(w.pay(), "/api/v1/payroll/pay-groups", body).andExpect(status().isForbidden());
        String created = postJson(keeper, "/api/v1/payroll/pay-groups", body).andExpect(status().isCreated())
                .andExpect(jsonPath("$.confidential").value(true)).andReturn().getResponse().getContentAsString();
        UUID exec = UUID.fromString(JsonPath.read(created, "$.id"));
        mvc.perform(get("/api/v1/payroll/pay-groups/" + exec + "/access").with(as(keeper)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.confidential").value(true))
                .andExpect(jsonPath("$.users[0].userAccountId").value(keeper.userId().toString()));

        // the group of the approved run becomes confidential: nobody named yet but the keeper adds himself later
        ADMIN.update("update pay.pay_group set is_confidential = true where id = ?", w.group());
        mvc.perform(get(run).with(as(w.pay()))).andExpect(status().isNotFound());
        mvc.perform(get(run).with(as(keeper))).andExpect(status().isNotFound());
        mvc.perform(get(run + "/employees").with(as(w.pay()))).andExpect(status().isNotFound());
        mvc.perform(get(run + "/bank-files").with(as(w.pay()))).andExpect(status().isNotFound());
        mvc.perform(get(run + "/gl-journals").with(as(w.pay()))).andExpect(status().isNotFound());
        String list = mvc.perform(get("/api/v1/payroll/runs").with(as(w.pay()))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(JsonPath.<List<String>>read(list, "$[*].id")).doesNotContain(w.run().toString());

        // the list is kept by the permission holder only (403 in scope without it, 404 outside the scope)
        mvc.perform(get(access).with(as(w.pay()))).andExpect(status().isForbidden());
        postJson(keeper, access, "{\"userAccountId\":\"" + w.pay().userId() + "\",\"note\":\"Kế toán lương\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.users[0].note").value("Kế toán lương"));
        postJson(keeper, access, "{\"userAccountId\":\"" + w.otherLe().userId() + "\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.users.length()").value(2));
        postJson(w.otherLe(), access, "{\"userAccountId\":\"" + w.otherLe().userId() + "\"}")
                .andExpect(status().isNotFound());

        mvc.perform(get(run).with(as(w.pay()))).andExpect(status().isOk());
        mvc.perform(get(run + "/bank-files").with(as(w.pay()))).andExpect(status().isOk());
        mvc.perform(get(run + "/gl-journals").with(as(w.pay()))).andExpect(status().isOk());
        mvc.perform(get(run).with(as(w.otherLe()))).andExpect(status().isNotFound()); // named, other LE
        mvc.perform(get(run).with(as(keeper))).andExpect(status().isNotFound()); // in scope, not named

        // removal is immediate; additions and removals are row-audited
        mvc.perform(delete(access + "/" + w.pay().userId()).with(as(keeper))).andExpect(status().isNoContent());
        mvc.perform(delete(access + "/" + w.pay().userId()).with(as(keeper))).andExpect(status().isNotFound());
        mvc.perform(get(run).with(as(w.pay()))).andExpect(status().isNotFound());
        Integer audited = ADMIN.queryForObject("""
                select count(*) from audit.audit_event
                 where tenant_id = ? and object_schema = 'pay' and object_type = 'pay_group_access'
                   and action in ('INSERT','DELETE')""", Integer.class, w.tenant());
        assertThat(audited).isGreaterThanOrEqualTo(4);
    }
}
