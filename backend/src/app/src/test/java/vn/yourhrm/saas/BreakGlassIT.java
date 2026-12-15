package vn.yourhrm.saas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static vn.yourhrm.shared.auth.api.PlatformOperator.PLATFORM_OPS;
import static vn.yourhrm.shared.auth.api.PlatformOperator.SECURITY_OFFICER;
import static vn.yourhrm.shared.auth.api.PlatformOperator.SUPPORT_AGENT;

import com.jayway.jsonpath.JsonPath;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import vn.yourhrm.saas.internal.application.bus.DeliveryWorker;
import vn.yourhrm.saas.internal.application.bus.OutboxRelay;
import vn.yourhrm.saas.internal.application.support.BreakGlassService;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * Automated two-person break-glass (BR-SAAS-036): request by one operator, approval only by a second vendor person,
 * access only in the named tenants and only inside the window (≤ 4 h, masked, READ refuses writes), every request in
 * the operator access log and the tenant audit, the tenant is notified, the access ends by either person or expiry.
 */
class BreakGlassIT extends IntegrationTest {

    @Autowired
    BreakGlassService breakGlass;

    @Autowired
    OutboxRelay relay;

    @Autowired
    DeliveryWorker worker;

    final UUID requester = Ids.newId();
    final UUID approver = Ids.newId();

    private static RequestPostProcessor operatorInTenant(UUID tenant, UUID operatorId, UUID requestId) {
        return jwt().jwt(j -> j.subject(operatorId.toString()).claim("tenant_id", tenant.toString())
                .claim("operator_id", operatorId.toString()).claim("support_grant_id", requestId.toString()));
    }

    private UUID request(UUID tenant, String mode, int hours) throws Exception {
        String res = mvc.perform(post("/api/v1/platform/support/break-glass/requests")
                        .with(asOperator(requester, PLATFORM_OPS)).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"tenantIds":["%s"],"incidentRef":"INC-42","reason":"Payroll queue stuck for all tenants",
                                 "accessMode":"%s","hours":%d}""".formatted(tenant, mode, hours)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("REQUESTED"))
                .andReturn().getResponse().getContentAsString();
        return UUID.fromString(JsonPath.read(res, "$.id"));
    }

    private void approve(UUID id) throws Exception {
        mvc.perform(post("/api/v1/platform/support/break-glass/requests/" + id + "/approve")
                        .with(asOperator(approver, SECURITY_OFFICER)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"note\":\"confirmed on the incident bridge\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("APPROVED"));
    }

    @Test
    void twoPersonApprovalWindowTenantBoundaryLogAndNotice() throws Exception {
        UUID tenant = FIX.tenant("bg-a");
        FIX.owner(tenant);
        FIX.legalEntity(tenant, "LE");
        TestUser dpo = FIX.user(tenant, "dpo@bg.local");
        UUID oversight = FIX.role(tenant, "R_BG_OVERSIGHT", false, "saas.operator_access_log.view");
        FIX.assign(dpo, oversight, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        UUID other = FIX.tenant("bg-b");
        FIX.owner(other);

        // validation and roles
        mvc.perform(post("/api/v1/platform/support/break-glass/requests").with(asOperator(requester, SUPPORT_AGENT))
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/platform/support/break-glass/requests").with(asOperator(requester, PLATFORM_OPS))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"tenantIds":["%s"],"incidentRef":"INC","reason":"x","hours":5}""".formatted(tenant)))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid-duration"));

        UUID id = request(tenant, "READ", 2);
        // requested only: no access
        mvc.perform(get("/api/v1/core/legal-entities").with(operatorInTenant(tenant, requester, id)))
                .andExpect(status().isForbidden());
        // the requester cannot approve their own request
        mvc.perform(post("/api/v1/platform/support/break-glass/requests/" + id + "/approve")
                        .with(asOperator(requester, PLATFORM_OPS)))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("second-approver-required"));
        approve(id);
        mvc.perform(post("/api/v1/platform/support/break-glass/requests/" + id + "/approve")
                        .with(asOperator(Ids.newId(), PLATFORM_OPS)))
                .andExpect(status().isConflict());

        // inside the window, in the named tenant: reads with the banner, masked, writes refused (READ)
        mvc.perform(get("/api/v1/core/legal-entities").with(operatorInTenant(tenant, requester, id)))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Support-Session", org.hamcrest.Matchers.containsString("masked=true")));
        mvc.perform(post("/api/v1/core/org-unit-types").with(operatorInTenant(tenant, requester, id))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"XX\",\"nameVi\":\"x\",\"nameEn\":\"x\"}"))
                .andExpect(status().isForbidden());
        // never in a tenant the request does not name (BR-SAAS-021/036)
        mvc.perform(get("/api/v1/core/legal-entities").with(operatorInTenant(other, requester, id)))
                .andExpect(status().isForbidden());
        // only the requester holds the access, not the approver
        mvc.perform(get("/api/v1/core/legal-entities").with(operatorInTenant(tenant, approver, id)))
                .andExpect(status().isForbidden());

        // operator access log: SESSION_START at approval, then each accepted request; tenant audit linked
        assertThat(ADMIN.queryForList("""
                select action from saas.operator_access_log
                 where tenant_id = ? and access_type = 'BREAK_GLASS' and operator_session_id = ?
                 order by occurred_at, id""", String.class, tenant, id)).startsWith("SESSION_START", "VIEW");
        assertThat(ADMIN.queryForObject("""
                select count(*) from saas.operator_access_log where tenant_id = ? and operator_session_id = ?""",
                Integer.class, other, id)).isZero();
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where tenant_id = ? and action = 'BREAK_GLASS_OPENED'
                   and object_id = ?""", Integer.class, tenant, id)).isEqualTo(1);
        assertThat(ADMIN.queryForObject("""
                select count(*) from saas.platform_audit_event where action in
                  ('support.BreakGlassRequested', 'support.BreakGlassApproved') and detail ->> 'break_glass_id' = ?""",
                Integer.class, id.toString())).isEqualTo(2);

        // the tenant is told (well within 24 h)
        assertThat(ADMIN.queryForObject("""
                select notified_at is not null and notify_due_at <= valid_from + interval '24 hours'
                  from saas.break_glass_access where tenant_id = ? and request_id = ?""", Boolean.class, tenant, id))
                .isTrue();
        relay.drain(500);
        worker.drain(50);
        assertThat(ADMIN.queryForList("""
                select recipient_user_id from core.notification
                 where tenant_id = ? and event_code = 'core.BreakGlassOpened'""", UUID.class, tenant))
                .contains(dpo.userId());

        // the approver ends it: access stops, SESSION_END with counts
        mvc.perform(post("/api/v1/platform/support/break-glass/requests/" + id + "/end")
                        .with(asOperator(Ids.newId(), PLATFORM_OPS)))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/platform/support/break-glass/requests/" + id + "/end")
                        .with(asOperator(approver, SECURITY_OFFICER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ENDED"))
                .andExpect(jsonPath("$.endReason").value("ENDED_BY_APPROVER"));
        mvc.perform(get("/api/v1/core/legal-entities").with(operatorInTenant(tenant, requester, id)))
                .andExpect(status().isForbidden());
        assertThat(ADMIN.queryForObject("""
                select session_summary ->> 'requests' from saas.break_glass_access
                 where tenant_id = ? and request_id = ?""", String.class, tenant, id)).isEqualTo("2");
    }

    @Test
    void rejectCancelExpiryAndDatabaseGuards() throws Exception {
        UUID tenant = FIX.tenant("bg-c");
        FIX.owner(tenant);

        UUID rejected = request(tenant, "READ", 1);
        mvc.perform(post("/api/v1/platform/support/break-glass/requests/" + rejected + "/reject")
                        .with(asOperator(approver, PLATFORM_OPS)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"note\":\"not needed\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("REJECTED"));

        UUID cancelled = request(tenant, "READ", 1);
        mvc.perform(post("/api/v1/platform/support/break-glass/requests/" + cancelled + "/cancel")
                        .with(asOperator(approver, PLATFORM_OPS)))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/platform/support/break-glass/requests/" + cancelled + "/cancel")
                        .with(asOperator(requester, PLATFORM_OPS)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED"));

        UUID expiring = request(tenant, "READ_WRITE", 4);
        approve(expiring);
        mvc.perform(get("/api/v1/core/legal-entities").with(operatorInTenant(tenant, requester, expiring)))
                .andExpect(status().isOk());
        ADMIN.update("""
                update saas.break_glass_request set valid_from = now() - interval '5 hours',
                       valid_to = now() - interval '1 hour' where id = ?""", expiring);
        ADMIN.update("""
                update saas.break_glass_access set valid_from = now() - interval '5 hours',
                       valid_to = now() - interval '1 hour', notify_due_at = now() - interval '5 hours'
                 where request_id = ?""", expiring);
        // Core refuses at once by the window, before any job runs
        mvc.perform(get("/api/v1/core/legal-entities").with(operatorInTenant(tenant, requester, expiring)))
                .andExpect(status().isForbidden());
        assertThat(breakGlass.expireDue()).isGreaterThanOrEqualTo(1);
        assertThat(ADMIN.queryForObject("select status from saas.break_glass_request where id = ?", String.class,
                expiring)).isEqualTo("EXPIRED");
        assertThat(ADMIN.queryForObject("""
                select count(*) from saas.operator_access_log where operator_session_id = ? and action = 'SESSION_END'""",
                Integer.class, expiring)).isEqualTo(1);
        assertThat(breakGlass.expireDue()).isZero();

        mvc.perform(get("/api/v1/platform/support/break-glass/requests").param("status", "EXPIRED")
                        .with(asOperator(approver, SECURITY_OFFICER)))
                .andExpect(status().isOk()).andExpect(jsonPath("$[?(@.id=='" + expiring + "')]").exists());

        // the database holds the two-person rule and the 4 h cap on its own
        assertThatThrownBy(() -> ADMIN.update(
                "update saas.break_glass_request set decided_by = requested_by where id = ?", rejected))
                .hasMessageContaining("break_glass_request_two_person_ck");
        assertThatThrownBy(() -> ADMIN.update("""
                update saas.break_glass_request set valid_to = valid_from + interval '5 hours' where id = ?""",
                expiring)).hasMessageContaining("break_glass_request_window_ck");
    }
}
