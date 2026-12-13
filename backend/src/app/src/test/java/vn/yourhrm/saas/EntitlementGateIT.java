package vn.yourhrm.saas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.jayway.jsonpath.JsonPath;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.RequestBuilder;
import vn.yourhrm.shared.common.entitlement.Entitlements.Access;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestEntitlements;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * BR-SAAS-008 on the real controllers: an endpoint of a module the tenant has not bought answers 403
 * {@code feature-not-entitled} before any permission check; an ended module answers reads and refuses changes with
 * {@code feature-read-only} (US-SAAS-007); always-on (baseline) endpoints are never gated (R2-18). The subscription
 * itself is the {@link TestEntitlements} stand-in; the resolver is covered by {@code EntitlementIT}.
 */
class EntitlementGateIT extends IntegrationTest {

    UUID tenant;
    TestUser owner;

    @BeforeEach
    void tenant() {
        tenant = FIX.tenant("ent-gate");
        owner = FIX.owner(tenant);
    }

    /** The problem code of the answer, or null when it is not a problem. */
    String code(RequestBuilder request) throws Exception {
        MvcResult r = mvc.perform(request).andReturn();
        String body = r.getResponse().getContentAsString();
        if (r.getResponse().getStatus() < 400 || !body.contains("\"code\"")) {
            return null;
        }
        return JsonPath.read(body, "$.code");
    }

    RequestBuilder postJson(String url) {
        return post(url).with(as(owner)).contentType(MediaType.APPLICATION_JSON).content("{}");
    }

    @Test
    void aModuleNotBoughtIsRefusedButItsBaselineStaysOn() throws Exception {
        TestEntitlements.set(tenant, "module.pay", Access.NONE);
        TestEntitlements.set(tenant, "module.att", Access.NONE);
        TestEntitlements.set(tenant, "module.hr", Access.NONE);

        assertThat(code(get("/api/v1/payroll/pay-groups").with(as(owner)))).isEqualTo("feature-not-entitled");
        assertThat(code(postJson("/api/v1/payroll/pay-groups"))).isEqualTo("feature-not-entitled");
        assertThat(code(get("/api/v1/payroll/payslips/ess").with(as(owner)))).isEqualTo("feature-not-entitled");
        assertThat(code(get("/api/v1/attendance/attendance-periods").with(as(owner)))).isEqualTo("feature-not-entitled");
        assertThat(code(postJson("/api/v1/attendance/holiday-calendars"))).isEqualTo("feature-not-entitled");
        assertThat(code(get("/api/v1/people/reports/labour-book").with(as(owner))))
                .isEqualTo("feature-not-entitled");

        // baseline (R2-18): pay scales / components, legal values, People master data, holiday calendar reads
        assertThat(code(get("/api/v1/payroll/pay-scales").with(as(owner)))).isNotIn(GATED);
        assertThat(code(get("/api/v1/payroll/components/as-of").with(as(owner)))).isNotIn(GATED);
        assertThat(code(get("/api/v1/payroll/labels").with(as(owner)))).isNotIn(GATED);
        assertThat(code(get("/api/v1/attendance/holiday-calendars").with(as(owner)))).isNotIn(GATED);
        assertThat(code(get("/api/v1/attendance/shifts").with(as(owner)))).isNotIn(GATED);
        assertThat(code(get("/api/v1/people/employees").with(as(owner)))).isNotIn(GATED);
    }

    @Test
    void anEndedModuleIsReadOnly() throws Exception {
        TestEntitlements.set(tenant, "module.pay", Access.READ_ONLY);

        assertThat(code(get("/api/v1/payroll/pay-groups").with(as(owner)))).isNotIn(GATED);
        assertThat(code(postJson("/api/v1/payroll/pay-groups"))).isEqualTo("feature-read-only");
        assertThat(code(get("/api/v1/payroll/payslips/ess").with(as(owner)))).isNotIn(GATED);

        // entitled again: the request reaches the handler (the permission / validation answers, not the gate)
        TestEntitlements.set(tenant, "module.pay", Access.ENABLED);
        assertThat(code(postJson("/api/v1/payroll/pay-groups"))).isNotIn(GATED);
    }

    @Test
    void aModuleBoughtForSomeLegalEntitiesIsCheckedForTheOneTheRequestIsAbout() throws Exception {
        UUID leA = FIX.legalEntity(tenant, "LE-A");
        UUID leB = FIX.legalEntity(tenant, "LE-B");
        TestEntitlements.set(tenant, "module.pay", leB, Access.NONE);
        UUID groupOfA = payGroup(leA, "PG_A");
        UUID groupOfB = payGroup(leB, "PG_B");
        // the body is read past the permission check: a payroll admin of both legal entities
        TestUser admin = FIX.user(tenant, "pay-admin-" + tenant.toString().substring(24) + "@test.local");
        FIX.assign(admin, FIX.role(tenant, "PAY_ADMIN", false, "pay.paygroup.view", "pay.paygroup.update"),
                "TENANT", java.util.List.of(), false, TestFixtures.EPOCH, null);

        // named in the query, in the body, or through the addressed record (pay group -> legal entity)
        assertThat(code(get("/api/v1/payroll/pay-groups").param("legalEntityId", leB.toString()).with(as(owner))))
                .isEqualTo("feature-not-entitled");
        assertThat(code(post("/api/v1/payroll/pay-groups").with(as(admin)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"legalEntityId\":\"" + leB + "\"}"))).isEqualTo("feature-not-entitled");
        assertThat(code(get("/api/v1/payroll/pay-groups/" + groupOfB).with(as(owner))))
                .isEqualTo("feature-not-entitled");

        assertThat(code(get("/api/v1/payroll/pay-groups").param("legalEntityId", leA.toString()).with(as(owner))))
                .isNotIn(GATED);
        assertThat(code(post("/api/v1/payroll/pay-groups").with(as(admin)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"legalEntityId\":\"" + leA + "\"}"))).isNotIn(GATED);
        assertThat(code(get("/api/v1/payroll/pay-groups/" + groupOfA).with(as(owner)))).isNotIn(GATED);
        // no legal entity named: the module is on for A
        assertThat(code(get("/api/v1/payroll/pay-groups").with(as(owner)))).isNotIn(GATED);
    }

    UUID payGroup(UUID legalEntity, String code) {
        UUID id = Ids.newId();
        ADMIN.update("""
                insert into pay.pay_group (tenant_id, id, code, name, legal_entity_id, pay_day, std_day_value)
                values (?, ?, ?, 'Nhóm lương', ?, 5, 26)""", tenant, id, code, legalEntity);
        return id;
    }

    static final java.util.List<String> GATED = java.util.List.of("feature-not-entitled", "feature-read-only");
}
