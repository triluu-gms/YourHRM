package vn.yourhrm.saas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static vn.yourhrm.shared.auth.api.PlatformOperator.SUPPORT_AGENT;

import com.jayway.jsonpath.JsonPath;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * "View as user" inside a support grant (BR-SAAS-035): only when the tenant approved it in the grant, inside the
 * window; the operator then has the user's own permissions cut to the grant (read only by default, masked), never
 * approvals / password / pay release / signing; every request in the tenant audit under both identities and in the
 * operator access log as IMPERSONATION; the banner header names the user.
 */
class ImpersonationIT extends IntegrationTest {

    final UUID agent = Ids.newId();

    private static RequestPostProcessor operatorInTenant(UUID tenant, UUID operatorId, UUID grantId) {
        return jwt().jwt(j -> j.subject(operatorId.toString()).claim("tenant_id", tenant.toString())
                .claim("operator_id", operatorId.toString()).claim("support_grant_id", grantId.toString()));
    }

    private UUID grant(UUID tenant, TestUser owner, boolean impersonation) throws Exception {
        String res = mvc.perform(post("/api/v1/platform/support/grants").with(asOperator(agent, SUPPORT_AGENT))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"tenantId":"%s","ticketRef":"SUP-35","modules":["core"],"accessMode":"READ_WRITE",
                                 "includesSensitive":false,"hours":2,"reason":"User cannot see the legal entity list",
                                 "allowsImpersonation":%s}""".formatted(tenant, impersonation)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.allowsImpersonation").value(impersonation))
                .andReturn().getResponse().getContentAsString();
        UUID id = UUID.fromString(JsonPath.read(res, "$.id"));
        UUID task = ADMIN.queryForObject("""
                select t.id from core.workflow_task t
                  join core.workflow_instance i on i.tenant_id = t.tenant_id and i.id = t.workflow_instance_id
                 where i.subject_id = ? and t.status = 'PENDING'""", UUID.class, id);
        mvc.perform(post("/api/v1/core/workflow/tasks/" + task + "/actions").with(as(owner))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"action\":\"APPROVE\",\"comment\":\"ok\"}"))
                .andExpect(status().isNoContent());
        return id;
    }

    private String impersonationUrl(UUID tenant, UUID grant) {
        return "/api/v1/platform/support/grants/" + tenant + "/" + grant + "/impersonation";
    }

    @Test
    void viewAsUserWithConsentReadOnlyBlockedActionsAndBothIdentities() throws Exception {
        UUID tenant = FIX.tenant("imp-a");
        TestUser owner = FIX.owner(tenant);
        FIX.legalEntity(tenant, "LE");
        TestUser clerk = FIX.user(tenant, "clerk@imp.local");
        UUID role = FIX.role(tenant, "R_IMP_CLERK", false, "core.legal_entity.view", "core.org_unit_type.update",
                "core.org_unit.view");
        FIX.assign(clerk, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);

        // no consent in the grant: no impersonation
        UUID plain = grant(tenant, owner, false);
        mvc.perform(post(impersonationUrl(tenant, plain)).with(asOperator(agent, SUPPORT_AGENT))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userAccountId\":\"%s\",\"reason\":\"repro\"}".formatted(clerk.userId())))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("impersonation-not-consented"));
        assertThat(ADMIN.queryForObject("""
                select (request_summary ->> 'allowsImpersonation') from core.workflow_instance where subject_id = ?""",
                String.class, plain)).isEqualTo("false");

        UUID g = grant(tenant, owner, true);
        // another operator cannot use the grant
        mvc.perform(post(impersonationUrl(tenant, g)).with(asOperator(Ids.newId(), SUPPORT_AGENT))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userAccountId\":\"%s\",\"reason\":\"repro\"}".formatted(clerk.userId())))
                .andExpect(status().isNotFound());
        mvc.perform(post(impersonationUrl(tenant, g)).with(asOperator(agent, SUPPORT_AGENT))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userAccountId\":\"%s\",\"reason\":\"reproduce the empty list\"}"
                                .formatted(clerk.userId())))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.readWrite").value(false));

        // reads as the user, with the banner naming the user
        mvc.perform(get("/api/v1/core/legal-entities").with(operatorInTenant(tenant, agent, g)))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Support-Session", Matchers.containsString("impersonating=" + clerk.userId())))
                .andExpect(header().string("X-Support-Session", Matchers.containsString("masked=true")));
        // read only by default, although the user and the grant could write
        mvc.perform(post("/api/v1/core/org-unit-types").with(operatorInTenant(tenant, agent, g))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"IMP1\",\"nameVi\":\"x\",\"nameEn\":\"x\"}"))
                .andExpect(status().isForbidden());

        // tenant audit: both identities; operator access log: IMPERSONATION with the user
        Map<String, Object> audit = ADMIN.queryForMap("""
                select actor_type, actor_id, operator_id, support_grant_id from audit.audit_event
                 where tenant_id = ? and action = 'IMPERSONATION_ACCESS' order by occurred_at limit 1""", tenant);
        assertThat(audit.get("actor_type")).isEqualTo("OPERATOR");
        assertThat(audit.get("actor_id")).isEqualTo(clerk.userId());
        assertThat(audit.get("operator_id")).isEqualTo(agent);
        assertThat(audit.get("support_grant_id")).isEqualTo(g);
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where tenant_id = ? and action = 'IMPERSONATION_DENIED'
                   and change ->> 'reason' = 'IMPERSONATION_READ_ONLY'""", Integer.class, tenant)).isEqualTo(1);
        assertThat(ADMIN.queryForList("""
                select action from saas.operator_access_log
                 where tenant_id = ? and access_type = 'IMPERSONATION' and impersonated_user_id = ?
                 order by occurred_at, id""", String.class, tenant, clerk.userId())).startsWith("SESSION_START", "VIEW");

        // read-write session: the user's own write works; approvals stay blocked whatever the mode
        mvc.perform(post(impersonationUrl(tenant, g)).with(asOperator(agent, SUPPORT_AGENT))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userAccountId\":\"%s\",\"reason\":\"fix the type\",\"readWrite\":true}"
                                .formatted(clerk.userId())))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.readWrite").value(true));
        assertThat(ADMIN.queryForObject("""
                select count(*) from saas.impersonation_session where tenant_id = ? and support_grant_id = ?
                   and end_reason = 'REPLACED'""", Integer.class, tenant, g)).isEqualTo(1);
        mvc.perform(post("/api/v1/core/org-unit-types").with(operatorInTenant(tenant, agent, g))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"IMP2\",\"nameVi\":\"x\",\"nameEn\":\"x\"}"))
                .andExpect(status().isCreated());
        mvc.perform(post("/api/v1/core/workflow/tasks/" + Ids.newId() + "/actions").with(operatorInTenant(tenant, agent, g))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"action\":\"APPROVE\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/saas/identity/me/password").with(operatorInTenant(tenant, agent, g))
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where tenant_id = ? and action = 'IMPERSONATION_DENIED'
                   and change ->> 'reason' = 'IMPERSONATION_BLOCKED_ACTION'""", Integer.class, tenant)).isEqualTo(2);
        // what the user may not do, the operator may not either: the clerk cannot read roles (a plain support
        // session of the same grant could)
        mvc.perform(get("/api/v1/core/roles").with(operatorInTenant(tenant, agent, g)))
                .andExpect(status().isForbidden());

        // the operator ends it: back to the plain support session
        mvc.perform(post(impersonationUrl(tenant, g) + "/end").with(asOperator(agent, SUPPORT_AGENT)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.endReason").value("ENDED_BY_OPERATOR"));
        mvc.perform(get("/api/v1/core/legal-entities").with(operatorInTenant(tenant, agent, g)))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Support-Session", Matchers.not(Matchers.containsString("impersonating"))));
        mvc.perform(get(impersonationUrl(tenant, g)).with(asOperator(agent, SUPPORT_AGENT)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2));

        // the tenant revokes the grant: any open session ends with it
        mvc.perform(post(impersonationUrl(tenant, g)).with(asOperator(agent, SUPPORT_AGENT))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userAccountId\":\"%s\",\"reason\":\"again\"}".formatted(clerk.userId())))
                .andExpect(status().isCreated());
        TestUser dpo = FIX.user(tenant, "dpo@imp.local");
        UUID oversight = FIX.role(tenant, "R_IMP_OVERSIGHT", false, "saas.support_grant.view",
                "saas.support_grant.update");
        FIX.assign(dpo, oversight, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        mvc.perform(post("/api/v1/saas/support-grants/" + g + "/revoke").with(as(dpo)))
                .andExpect(status().isOk());
        assertThat(ADMIN.queryForObject("""
                select count(*) from saas.impersonation_session where tenant_id = ? and support_grant_id = ?
                   and ended_at is null""", Integer.class, tenant, g)).isZero();
        // D-dev3-06: the session summary names the users viewed as
        assertThat(ADMIN.queryForObject("""
                select session_summary -> 'impersonatedUsers' ->> 0 from saas.support_grant
                 where tenant_id = ? and id = ?""", String.class, tenant, g)).isEqualTo(clerk.userId().toString());
        // D-dev3-06/08: the approver's inbox shows "impersonation included" first
        assertThat(ADMIN.queryForObject("""
                select request_summary ->> 'impersonation' from core.workflow_instance where subject_id = ?""",
                String.class, g)).isEqualTo("INCLUDED");
        mvc.perform(get("/api/v1/core/legal-entities").with(operatorInTenant(tenant, agent, g)))
                .andExpect(status().isForbidden());
    }

    /** D-dev3-07/08: viewing as the Owner is allowed, but exports, credentials and owner-only actions never run. */
    @Test
    void viewAsOwnerRefusesExportsCredentialsAndOwnerActionsButLogsTheAttempt() throws Exception {
        UUID tenant = FIX.tenant("imp-o");
        TestUser owner = FIX.owner(tenant);
        UUID g = grant(tenant, owner, true);
        mvc.perform(post(impersonationUrl(tenant, g)).with(asOperator(agent, SUPPORT_AGENT))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userAccountId\":\"%s\",\"reason\":\"owner screen\",\"readWrite\":true}"
                                .formatted(owner.userId())))
                .andExpect(status().isCreated());

        for (String path : List.of("/api/v1/saas/identity/security-report.csv",
                "/api/v1/saas/reports/core.users/export")) {
            mvc.perform(get(path).with(operatorInTenant(tenant, agent, g)))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("blocked-during-impersonation"));
        }
        for (String path : List.of("/api/v1/saas/api-clients", "/api/v1/saas/webhooks",
                "/api/v1/saas/lifecycle/offboarding", "/api/v1/saas/ownership-transfers",
                "/api/v1/core/workflow/tasks/" + Ids.newId() + "/actions")) {
            mvc.perform(post(path).with(operatorInTenant(tenant, agent, g))
                            .contentType(MediaType.APPLICATION_JSON).content("{}"))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("blocked-during-impersonation"));
        }
        // D-dev3-13: handlers marked @BlockedDuringImpersonation, whatever their path
        mvc.perform(put("/api/v1/saas/identity/sso/policy").with(operatorInTenant(tenant, agent, g))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"ssoOnlyRoleCodes\":[]}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("blocked-during-impersonation"));
        mvc.perform(delete("/api/v1/saas/identity/sso/connections/" + Ids.newId()).with(operatorInTenant(tenant, agent, g)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("blocked-during-impersonation"));
        // every refused attempt is in the tenant's operator access log, exports as EXPORT
        assertThat(ADMIN.queryForList("""
                select action || ':' || (detail ->> 'blocked') from saas.operator_access_log
                 where tenant_id = ? and access_type = 'IMPERSONATION' and detail ->> 'blocked' is not null
                 order by occurred_at, id""", String.class, tenant)).containsExactly(
                "EXPORT:IMPERSONATION_BLOCKED_EXPORT", "EXPORT:IMPERSONATION_BLOCKED_EXPORT",
                "CHANGE:IMPERSONATION_BLOCKED_CREDENTIAL", "CHANGE:IMPERSONATION_BLOCKED_CREDENTIAL",
                "CHANGE:IMPERSONATION_BLOCKED_OWNER_ACTION", "CHANGE:IMPERSONATION_BLOCKED_OWNER_ACTION",
                "CHANGE:IMPERSONATION_BLOCKED_ACTION", "CHANGE:BLOCKED:CREDENTIAL", "CHANGE:BLOCKED:CREDENTIAL");
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where tenant_id = ? and action = 'IMPERSONATION_DENIED'""",
                Integer.class, tenant)).isEqualTo(7);
        // ordinary reads still work as the owner
        mvc.perform(get("/api/v1/core/roles").with(operatorInTenant(tenant, agent, g)))
                .andExpect(status().isOk());
    }
}
