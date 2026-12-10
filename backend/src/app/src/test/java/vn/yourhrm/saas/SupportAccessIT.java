package vn.yourhrm.saas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static vn.yourhrm.shared.auth.api.PlatformOperator.COMMERCIAL_ADMIN;
import static vn.yourhrm.shared.auth.api.PlatformOperator.PLATFORM_OPS;
import static vn.yourhrm.shared.auth.api.PlatformOperator.SECURITY_OFFICER;
import static vn.yourhrm.shared.auth.api.PlatformOperator.SUPPORT_AGENT;

import com.jayway.jsonpath.JsonPath;
import java.io.ByteArrayInputStream;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import vn.yourhrm.saas.internal.application.bus.DeliveryWorker;
import vn.yourhrm.saas.internal.application.bus.OutboxRelay;
import vn.yourhrm.saas.internal.application.support.SupportGrantService;
import vn.yourhrm.shared.auth.api.MaskLevel;
import vn.yourhrm.shared.auth.api.SensitiveDataAccess;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.SupportSession;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * Platform support access end to end (EP-SAAS-03; BR-SAAS-033/034/036/037/085): an operator requests a grant, the
 * tenant owner approves it in the Core workflow, the operator works in the tenant only inside the window (masked,
 * read-only for READ), every access is in the tenant audit AND the operator access log, the tenant views / exports
 * the log and revokes the grant, the session summary reaches the tenant, the expiry job ends grants, and break-glass
 * is only recorded.
 */
class SupportAccessIT extends IntegrationTest {

    @Autowired
    SupportGrantService grants;

    @Autowired
    SensitiveDataAccess sensitive;

    @Autowired
    OutboxRelay relay;

    @Autowired
    DeliveryWorker worker;

    final UUID agent = Ids.newId();

    private static RequestPostProcessor operatorInTenant(UUID tenant, UUID operatorId, UUID grantId) {
        return jwt().jwt(j -> j.subject(operatorId.toString()).claim("tenant_id", tenant.toString())
                .claim("operator_id", operatorId.toString()).claim("support_grant_id", grantId.toString()));
    }

    private UUID request(UUID tenant, String mode, boolean sensitiveFlag, int hours) throws Exception {
        String body = """
                {"tenantId":"%s","ticketRef":"SUP-1001","modules":["core"],"accessMode":"%s",
                 "includesSensitive":%s,"hours":%d,"reason":"Tenant reports wrong legal entity list"}"""
                .formatted(tenant, mode, sensitiveFlag, hours);
        String res = mvc.perform(post("/api/v1/platform/support/grants").with(asOperator(agent, SUPPORT_AGENT))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("REQUESTED"))
                .andExpect(jsonPath("$.workflowInstanceId").isNotEmpty())
                .andReturn().getResponse().getContentAsString();
        return UUID.fromString(JsonPath.read(res, "$.id"));
    }

    private void decide(TestUser owner, UUID grant, String action) throws Exception {
        UUID task = ADMIN.queryForObject("""
                select t.id from core.workflow_task t
                  join core.workflow_instance i on i.tenant_id = t.tenant_id and i.id = t.workflow_instance_id
                 where i.subject_id = ? and t.status = 'PENDING'""", UUID.class, grant);
        mvc.perform(post("/api/v1/core/workflow/tasks/" + task + "/actions").with(as(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"" + action + "\",\"comment\":\"ok for SUP-1001\"}"))
                .andExpect(status().isNoContent());
    }

    @Test
    void grantLifecycleAccessLogAndOversight() throws Exception {
        UUID tenant = FIX.tenant("sup-life");
        TestUser owner = FIX.owner(tenant);
        FIX.legalEntity(tenant, "LE");
        TestUser admin = FIX.user(tenant, "dpo@test.local");
        UUID oversight = FIX.role(tenant, "R_SUPPORT_OVERSIGHT", false, "saas.support_grant.view",
                "saas.support_grant.update", "saas.operator_access_log.view", "saas.operator_access_log.export");
        FIX.assign(admin, oversight, "TENANT", List.of(), true, vn.yourhrm.support.TestFixtures.EPOCH, null);

        // only a support agent requests; at most 72 h; the module list is checked
        mvc.perform(post("/api/v1/platform/support/grants").with(asOperator(agent, COMMERCIAL_ADMIN))
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/platform/support/grants").with(asOperator(agent, SUPPORT_AGENT))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"tenantId":"%s","ticketRef":"T","modules":["core"],"hours":73,"reason":"x"}"""
                                .formatted(tenant)))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("invalid-duration"));

        UUID grant = request(tenant, "READ", false, 4);
        // requested only: no access yet (no default access)
        mvc.perform(get("/api/v1/core/legal-entities").with(operatorInTenant(tenant, agent, grant)))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("support-grant-invalid"));
        assertThat(ADMIN.queryForObject("""
                select requester_user_id is null and external_requester like '%platform support%'
                  from core.workflow_instance where subject_id = ?""", Boolean.class, grant)).isTrue();

        decide(owner, grant, "APPROVE");
        Map<String, Object> g = ADMIN.queryForMap("""
                select status, approved_by, extract(epoch from valid_to - valid_from)::int as secs
                  from saas.support_grant where id = ?""", grant);
        assertThat(g.get("status")).isEqualTo("APPROVED");
        assertThat(g.get("approved_by")).isEqualTo(owner.userId());
        assertThat(g.get("secs")).isEqualTo(4 * 3600);

        // inside the window: reads work with the banner header, writes are refused (READ grant)
        mvc.perform(get("/api/v1/core/legal-entities").with(operatorInTenant(tenant, agent, grant)))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Support-Session", org.hamcrest.Matchers.containsString("mode=READ;")))
                .andExpect(header().string("X-Support-Session", org.hamcrest.Matchers.containsString("masked=true")));
        mvc.perform(post("/api/v1/core/org-unit-types").with(operatorInTenant(tenant, agent, grant))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"XX\",\"nameVi\":\"x\",\"nameEn\":\"x\"}"))
                .andExpect(status().isForbidden());
        // the operator never reaches the tenant's oversight of support access
        mvc.perform(get("/api/v1/saas/operator-access-log").with(operatorInTenant(tenant, agent, grant)))
                .andExpect(status().isForbidden());
        assertThat(ADMIN.queryForObject("select status from saas.support_grant where id = ?", String.class, grant))
                .isEqualTo("ACTIVE");

        // masking: full by default (BR-SAAS-034)
        var session = new SupportSession(agent, grant, Set.of("core"), false, false, java.time.Instant.now().plusSeconds(600));
        MaskLevel level = TenantContext.callWith(new TenantContext(tenant, null, null, null, null),
                () -> SupportSession.callWith(session, () -> sensitive.maskLevelFor("core.legal_entity.view")));
        assertThat(level).isEqualTo(MaskLevel.PII_AND_PAY);

        // every accepted request is in the access log AND linked to its tenant audit event
        List<Map<String, Object>> log = ADMIN.queryForList("""
                select l.action, l.audit_event_id, a.action as audit_action
                  from saas.operator_access_log l
                  left join audit.audit_event a on a.tenant_id = l.tenant_id and a.id = l.audit_event_id
                 where l.tenant_id = ? and l.support_grant_id = ? order by l.occurred_at, l.id""", tenant, grant);
        assertThat(log).extracting(m -> m.get("action"))
                .containsExactly("SESSION_START", "VIEW", "CHANGE", "VIEW");
        assertThat(log.subList(1, 4)).allMatch(m -> "SUPPORT_ACCESS".equals(m.get("audit_action")));

        // the tenant views, filters and exports the log
        mvc.perform(get("/api/v1/saas/operator-access-log").param("supportGrantId", grant.toString()).with(as(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(4))
                .andExpect(jsonPath("$[0].operatorName").value("" + agent))
                .andExpect(jsonPath("$[0].ticketRef").value("SUP-1001"));
        mvc.perform(get("/api/v1/saas/operator-access-log").param("action", "CHANGE").with(as(admin)))
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].detail.path").value("/api/v1/core/org-unit-types"));
        byte[] xlsx = mvc.perform(get("/api/v1/saas/operator-access-log/export").param("lang", "en").with(as(admin)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(xlsx))) {
            assertThat(wb.getSheetAt(0).getRow(0).getCell(1).getStringCellValue()).isEqualTo("Operator");
            assertThat(wb.getSheetAt(0).getLastRowNum()).isEqualTo(4);
        }
        mvc.perform(get("/api/v1/saas/support-grants").with(as(admin)))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].status").value("ACTIVE"));

        // the tenant revokes: access ends at once, the summary is kept and sent
        mvc.perform(post("/api/v1/saas/support-grants/" + grant + "/revoke").with(as(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REVOKED"))
                .andExpect(jsonPath("$.endReason").value("REVOKED_BY_TENANT"))
                .andExpect(jsonPath("$.sessionSummary.requests").value(3))
                .andExpect(jsonPath("$.sessionSummary.changes").value(1));
        mvc.perform(get("/api/v1/core/legal-entities").with(operatorInTenant(tenant, agent, grant)))
                .andExpect(status().isForbidden());
        assertThat(ADMIN.queryForObject("""
                select count(*) from saas.outbox_event where tenant_id = ? and event_type = 'saas.SupportGrantEnded'
                   and aggregate_id = ?""", Integer.class, tenant, grant)).isEqualTo(1);
        relay.drain(500);
        worker.drain(50);
        assertThat(ADMIN.queryForList("""
                select recipient_user_id from core.notification
                 where tenant_id = ? and event_code = 'core.SupportSessionEnded'""", UUID.class, tenant))
                .contains(admin.userId());

        // the grant's life is row-audited in the tenant audit store
        assertThat(ADMIN.queryForList("""
                select actor_type from audit.audit_event
                 where tenant_id = ? and object_type = 'support_grant' and object_id = ? order by occurred_at""",
                String.class, tenant, grant)).contains("OPERATOR", "USER");
        // and the request is in the platform chain
        assertThat(ADMIN.queryForObject("""
                select count(*) from saas.platform_audit_event where action = 'support.GrantRequested'
                   and actor_id = ? and detail ->> 'support_grant_id' = ?""", Integer.class, agent,
                grant.toString())).isEqualTo(1);
    }

    @Test
    void rejectionWithdrawalAndExpiry() throws Exception {
        UUID tenant = FIX.tenant("sup-exp");
        TestUser owner = FIX.owner(tenant);

        UUID rejected = request(tenant, "READ", false, 2);
        decide(owner, rejected, "REJECT");
        assertThat(ADMIN.queryForObject("select status from saas.support_grant where id = ?", String.class, rejected))
                .isEqualTo("REJECTED");

        UUID withdrawn = request(tenant, "READ_WRITE", true, 2);
        mvc.perform(post("/api/v1/platform/support/grants/" + tenant + "/" + withdrawn + "/end")
                        .with(asOperator(Ids.newId(), SUPPORT_AGENT)))
                .andExpect(status().isNotFound()); // another operator's grant
        mvc.perform(post("/api/v1/platform/support/grants/" + tenant + "/" + withdrawn + "/end")
                        .with(asOperator(agent, SUPPORT_AGENT)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.endReason").value("WITHDRAWN"));
        assertThat(ADMIN.queryForObject("select status from core.workflow_instance where subject_id = ?",
                String.class, withdrawn)).isEqualTo("CANCELLED");

        UUID expiring = request(tenant, "READ_WRITE", true, 1);
        decide(owner, expiring, "APPROVE");
        mvc.perform(get("/api/v1/core/legal-entities").with(operatorInTenant(tenant, agent, expiring)))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Support-Session", org.hamcrest.Matchers.containsString("masked=false")));
        ADMIN.update("""
                update saas.support_grant set valid_from = now() - interval '2 hours', valid_to = now() - interval '1 hour'
                 where id = ?""", expiring);
        assertThat(grants.expireDue()).isGreaterThanOrEqualTo(1);
        Map<String, Object> g = ADMIN.queryForMap("select status, end_reason, session_summary::text as s "
                + "from saas.support_grant where id = ?", expiring);
        assertThat(g.get("status")).isEqualTo("EXPIRED");
        assertThat(g.get("end_reason")).isEqualTo("EXPIRED");
        assertThat((String) g.get("s")).contains("\"requests\": 1");
        assertThat(ADMIN.queryForObject("""
                select count(*) from saas.operator_access_log where support_grant_id = ? and action = 'SESSION_END'""",
                Integer.class, expiring)).isEqualTo(1);
        assertThat(grants.expireDue()).isZero(); // idempotent for this grant

        // the operator sees its own grants
        mvc.perform(get("/api/v1/platform/support/grants").param("tenantId", tenant.toString())
                        .with(asOperator(agent, SUPPORT_AGENT)))
                .andExpect(jsonPath("$.length()").value(3));
    }

    @Test
    void breakGlassIsOnlyRecordedAndTheAccessLogIsAppendOnly() throws Exception {
        UUID tenant = FIX.tenant("sup-bg");
        UUID ops = Ids.newId();
        mvc.perform(post("/api/v1/platform/support/break-glass").with(asOperator(ops, PLATFORM_OPS))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"tenantIds":["%s"],"incidentRef":"INC-7","reason":"DB outage",
                                 "secondApproverId":"%s"}""".formatted(tenant, ops)))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("second-approver-required"));
        mvc.perform(post("/api/v1/platform/support/break-glass").with(asOperator(ops, PLATFORM_OPS))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"tenantIds":["%s"],"incidentRef":"INC-7","reason":"DB outage",
                                 "secondApproverId":"%s","startedAt":"2026-12-10T01:00:00Z",
                                 "endedAt":"2026-12-10T02:30:00Z"}""".formatted(tenant, Ids.newId())))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].accessType").value("BREAK_GLASS"));
        assertThat(ADMIN.queryForObject("""
                select count(*) from saas.operator_access_log l join audit.audit_event a
                    on a.tenant_id = l.tenant_id and a.id = l.audit_event_id
                 where l.tenant_id = ? and l.access_type = 'BREAK_GLASS' and a.action = 'BREAK_GLASS_ACCESS'
                   and a.operator_id = ?""", Integer.class, tenant, ops)).isEqualTo(2);
        mvc.perform(get("/api/v1/platform/audit/operator-access").param("tenantId", tenant.toString())
                        .with(asOperator(Ids.newId(), SECURITY_OFFICER)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2));
        mvc.perform(get("/api/v1/platform/audit/operator-access").with(asOperator(ops, PLATFORM_OPS)))
                .andExpect(status().isForbidden());
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> ADMIN.update(
                "update saas.operator_access_log set reason = 'x' where tenant_id = ?", tenant))
                .hasMessageContaining("append");
    }
}
