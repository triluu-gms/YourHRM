package vn.yourhrm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.core.internal.application.RoleGrantExpiryJob;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * Time-bound privileged role grants approved through the workflow engine, their expiry job (BR-CORE-036) and
 * segregation-of-duties rules (BR-CORE-037).
 */
class RoleGrantAndSodIT extends IntegrationTest {

    static final LocalDate TODAY = LocalDate.now(ZoneId.of("Asia/Ho_Chi_Minh"));

    @Autowired
    RoleGrantExpiryJob expiryJob;

    static UUID tenant;
    static TestUser owner;
    static TestUser approver;
    static TestUser requester; // an HR delegate who may grant roles but is not a Tenant Owner
    static UUID userAdmin; // privileged
    static UUID leViewer;
    static UUID orgViewer;

    @BeforeAll
    static void data() {
        tenant = FIX.tenant("grant");
        owner = FIX.owner(tenant);
        UUID ownerRole = ADMIN.queryForObject("select id from core.role where tenant_id = ? and code = 'TENANT_OWNER'",
                UUID.class, tenant);
        approver = FIX.user(tenant, "approver-" + UUID.randomUUID() + "@test.local");
        FIX.assign(approver, ownerRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        userAdmin = FIX.role(tenant, "USER_ADMIN", false, "core.role_assignment.create", "core.user.view");
        UUID delegate = FIX.role(tenant, "HR_DELEGATE", false, "core.role_assignment.create", "core.role_assignment.view",
                "core.user.view");
        requester = FIX.user(tenant, "delegate-" + UUID.randomUUID() + "@test.local");
        FIX.assign(requester, delegate, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        leViewer = FIX.role(tenant, "LE_VIEWER", false, "core.legal_entity.view");
        orgViewer = FIX.role(tenant, "ORG_VIEWER", false, "core.org_unit.view");
    }

    private ResultActions grant(TestUser u, String body) throws Exception {
        return grantAs(requester, u, body);
    }

    private ResultActions grantAs(TestUser actor, TestUser u, String body) throws Exception {
        return mvc.perform(post("/api/v1/core/users/" + u.userId() + "/role-assignments").with(as(actor))
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private UUID pendingTask(TestUser user) throws Exception {
        String json = mvc.perform(get("/api/v1/core/workflow/tasks").with(as(user)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        List<String> ids = JsonPath.read(json, "$[?(@.processTypeCode == 'core.ROLE_GRANT')].taskId");
        assertThat(ids).isNotEmpty();
        return UUID.fromString(ids.getLast());
    }

    private String privilegedRequest(TestUser u) throws Exception {
        String body = grant(u, """
                {"roleId":"%s","scopeType":"TENANT","validTo":"%s","reason":"Thay thế HR nghỉ phép"}"""
                .formatted(userAdmin, TODAY.plusDays(30)))
                .andExpect(status().isAccepted())
                .andExpect(header().exists("Location"))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.roleCode").value("USER_ADMIN"))
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.id");
    }

    @Test
    void privilegedGrantNeedsAReasonAndAnApprovalThenBecomesAnAssignment() throws Exception {
        TestUser u = FIX.user(tenant, "p-" + UUID.randomUUID() + "@test.local");
        grant(u, "{\"roleId\":\"%s\",\"scopeType\":\"TENANT\"}".formatted(userAdmin))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("reason-required"));

        String id = privilegedRequest(u);
        assertThat(ADMIN.queryForObject("select count(*) from core.role_assignment where user_id = ?", Integer.class,
                u.userId())).isZero();
        // one open request per user and role
        grant(u, """
                {"roleId":"%s","scopeType":"TENANT","reason":"again"}""".formatted(userAdmin))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("grant-request-pending"));

        UUID task = pendingTask(approver);
        mvc.perform(post("/api/v1/core/workflow/tasks/" + task + "/actions").with(as(approver))
                .contentType(MediaType.APPLICATION_JSON).content("{\"action\":\"APPROVE\"}"))
                .andExpect(status().isNoContent());

        String view = mvc.perform(get("/api/v1/core/role-grant-requests/" + id).with(as(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"))
                .andReturn().getResponse().getContentAsString();
        UUID assignment = UUID.fromString(JsonPath.read(view, "$.assignmentId"));
        assertThat(ADMIN.queryForObject("select grant_request_id from core.role_assignment where id = ?", UUID.class,
                assignment)).isEqualTo(UUID.fromString(id));
        assertThat(ADMIN.queryForObject("select valid_to from core.role_assignment where id = ?", LocalDate.class,
                assignment)).isEqualTo(TODAY.plusDays(30));
        // the grantee is told
        assertThat(ADMIN.queryForObject("""
                select count(*) from core.notification where tenant_id = ? and recipient_user_id = ?
                   and event_code = 'core.RoleGrantApproved'""", Integer.class, tenant, u.userId())).isOne();
        mvc.perform(get("/api/v1/core/role-grant-requests").param("userId", u.userId().toString()).with(as(owner)))
                .andExpect(jsonPath("$[*].id", hasItem(id)));
    }

    @Test
    void rejectedAndWithdrawnRequestsGrantNothing() throws Exception {
        TestUser u = FIX.user(tenant, "r-" + UUID.randomUUID() + "@test.local");
        String rejected = privilegedRequest(u);
        UUID task = pendingTask(approver);
        mvc.perform(post("/api/v1/core/workflow/tasks/" + task + "/actions").with(as(approver))
                .contentType(MediaType.APPLICATION_JSON).content("{\"action\":\"REJECT\",\"comment\":\"Không cần\"}"))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/core/role-grant-requests/" + rejected).with(as(owner)))
                .andExpect(jsonPath("$.status").value("REJECTED"));

        String withdrawn = privilegedRequest(u);
        mvc.perform(post("/api/v1/core/role-grant-requests/" + withdrawn + "/withdraw").with(as(requester)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("WITHDRAWN"));
        assertThat(ADMIN.queryForObject("select count(*) from core.role_assignment where user_id = ?", Integer.class,
                u.userId())).isZero();
    }

    /**
     * PM decisions CORE-P2-01/02: a Tenant Owner's own request is self-approved through the workflow engine (an
     * APPROVED instance with a SELF_APPROVE trail entry and a WORKFLOW_SELF_APPROVE audit), still with a reason and SoD.
     */
    @Test
    void aTenantOwnersRequestIsSelfApprovedButStillNeedsAReasonAndPassesSod() throws Exception {
        TestUser u = FIX.user(tenant, "so-" + UUID.randomUUID() + "@test.local");
        grantAs(owner, u, "{\"roleId\":\"%s\",\"scopeType\":\"TENANT\"}".formatted(userAdmin))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("reason-required"));
        String body = grantAs(owner, u, """
                {"roleId":"%s","scopeType":"TENANT","reason":"Owner grants a deputy"}""".formatted(userAdmin))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("APPROVED"))
                .andReturn().getResponse().getContentAsString();
        String id = JsonPath.read(body, "$.id");
        UUID instance = UUID.fromString(JsonPath.read(body, "$.workflowInstanceId"));
        UUID assignment = UUID.fromString(JsonPath.read(body, "$.assignmentId"));
        assertThat(ADMIN.queryForObject("select grant_request_id from core.role_assignment where id = ?", UUID.class,
                assignment)).isEqualTo(UUID.fromString(id));
        assertThat(ADMIN.queryForObject("""
                select status from core.workflow_instance where tenant_id = ? and id = ? and subject_id = ?""",
                String.class, tenant, instance, UUID.fromString(id))).isEqualTo("APPROVED");
        assertThat(ADMIN.queryForObject("""
                select count(*) from core.workflow_action_log where tenant_id = ? and workflow_instance_id = ?
                   and action = 'SELF_APPROVE' and actor_user_id = ?""", Integer.class,
                tenant, instance, owner.userId())).isOne();
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where tenant_id = ? and action = 'WORKFLOW_SELF_APPROVE'
                   and object_type = 'workflow_instance' and object_id = ? and actor_id = ?""", Integer.class,
                tenant, instance, owner.userId())).isOne();
        assertThat(ADMIN.queryForObject("""
                select status from core.workflow_callback where tenant_id = ? and workflow_instance_id = ?""",
                String.class, tenant, instance)).isEqualTo("ACKED");

        // SoD BLOCK still refuses, even for the owner
        UUID locViewer = FIX.role(tenant, "LOC_VIEWER", false, "core.location.view");
        TestUser blocked = FIX.user(tenant, "sb-" + UUID.randomUUID() + "@test.local");
        FIX.assign(blocked, locViewer, "TENANT", List.of(), true, TODAY.minusDays(1), null);
        mvc.perform(post("/api/v1/core/sod-rules").with(as(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"code":"OWNER_SOD","name":"Users vs locations","ruleType":"PERMISSION_PAIR",
                                 "permissionA":"core.user.view","permissionB":"core.location.view",
                                 "enforcement":"BLOCK","status":"ACTIVE"}"""))
                .andExpect(status().isCreated());
        grantAs(owner, blocked, """
                {"roleId":"%s","scopeType":"TENANT","reason":"Owner grants"}""".formatted(userAdmin))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("sod-conflict"));
        assertThat(ADMIN.queryForObject("select count(*) from core.role_assignment where user_id = ? and role_id = ?",
                Integer.class, blocked.userId(), userAdmin)).isZero();
    }

    @Test
    void ordinaryRolesAreGrantedAtOnce() throws Exception {
        TestUser u = FIX.user(tenant, "o-" + UUID.randomUUID() + "@test.local");
        grant(u, "{\"roleId\":\"%s\",\"scopeType\":\"TENANT\"}".formatted(leViewer))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.roleCode").value("LE_VIEWER"));
    }

    @Test
    void sodRulesBlockOrWarnAndShowInTheConflictReport() throws Exception {
        String rule = mvc.perform(post("/api/v1/core/sod-rules").with(as(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"code":"LE_VS_ORG","name":"LE vs org","ruleType":"PERMISSION_PAIR",
                                 "permissionA":"core.legal_entity.view","permissionB":"core.org_unit.view",
                                 "enforcement":"BLOCK","status":"ACTIVE"}"""))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String ruleId = JsonPath.read(rule, "$.id");
        mvc.perform(post("/api/v1/core/sod-rules").with(as(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"code":"LE_VS_ORG","name":"dup","ruleType":"PERMISSION_PAIR",
                                 "permissionA":"core.legal_entity.view","permissionB":"core.org_unit.view",
                                 "enforcement":"BLOCK","status":"ACTIVE"}"""))
                .andExpect(status().isConflict());
        mvc.perform(post("/api/v1/core/sod-rules").with(as(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"code":"BAD","name":"bad","ruleType":"PERMISSION_PAIR",
                                 "permissionA":"core.nope.view","permissionB":"core.org_unit.view",
                                 "enforcement":"BLOCK","status":"ACTIVE"}"""))
                .andExpect(status().isUnprocessableContent());

        TestUser u = FIX.user(tenant, "s-" + UUID.randomUUID() + "@test.local");
        FIX.assign(u, leViewer, "TENANT", List.of(), true, TODAY.minusDays(1), null);

        mvc.perform(post("/api/v1/core/sod-rules/check").with(as(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"%s\",\"roleId\":\"%s\"}".formatted(u.userId(), orgViewer)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.blocking[0].ruleCode").value("LE_VS_ORG"));
        grant(u, "{\"roleId\":\"%s\",\"scopeType\":\"TENANT\"}".formatted(orgViewer))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("sod-conflict"));

        // switch to WARN: the grant goes through and carries the warning
        String current = mvc.perform(get("/api/v1/core/sod-rules/" + ruleId).with(as(owner)))
                .andReturn().getResponse().getContentAsString();
        int version = JsonPath.read(current, "$.version");
        mvc.perform(put("/api/v1/core/sod-rules/" + ruleId).with(as(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"code":"LE_VS_ORG","name":"LE vs org","ruleType":"PERMISSION_PAIR",
                                 "permissionA":"core.legal_entity.view","permissionB":"core.org_unit.view",
                                 "enforcement":"WARN","status":"ACTIVE","version":%d}""".formatted(version)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.enforcement").value("WARN"));
        grant(u, "{\"roleId\":\"%s\",\"scopeType\":\"TENANT\"}".formatted(orgViewer))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.sodWarnings[0].ruleCode").value("LE_VS_ORG"));

        mvc.perform(get("/api/v1/core/sod-rules/conflicts").with(as(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.userId == '" + u.userId() + "')].ruleCode", hasItem("LE_VS_ORG")));

        mvc.perform(delete("/api/v1/core/sod-rules/" + ruleId).with(as(owner))).andExpect(status().isNoContent());
    }

    @Test
    void expiryJobRemindsThenEndsGrantsOnceAndIsRerunnable() throws Exception {
        TestUser soon = FIX.user(tenant, "e1-" + UUID.randomUUID() + "@test.local");
        TestUser ended = FIX.user(tenant, "e2-" + UUID.randomUUID() + "@test.local");
        UUID a1 = FIX.assign(soon, leViewer, "TENANT", List.of(), true, TODAY.minusDays(10), TODAY.plusDays(3));
        UUID a2 = FIX.assign(ended, leViewer, "TENANT", List.of(), true, TODAY.minusDays(10), TODAY);

        RoleGrantExpiryJob.Result first = inTenant(() -> expiryJob.run(TODAY));
        assertThat(first.reminded()).isGreaterThanOrEqualTo(1);
        assertThat(first.expired()).isGreaterThanOrEqualTo(1);
        assertThat(ADMIN.queryForObject("select expiry_reminded_at is not null from core.role_assignment where id = ?",
                Boolean.class, a1)).isTrue();
        assertThat(ADMIN.queryForObject("select expiry_processed_at is not null from core.role_assignment where id = ?",
                Boolean.class, a2)).isTrue();
        assertThat(ADMIN.queryForObject("""
                select count(*) from core.notification where tenant_id = ? and recipient_user_id = ?
                   and event_code = 'core.RoleGrantExpired'""", Integer.class, tenant, ended.userId())).isOne();

        RoleGrantExpiryJob.Result again = inTenant(() -> expiryJob.run(TODAY));
        assertThat(again.reminded()).isZero();
        assertThat(again.expired()).isZero();
    }

    private static <T> T inTenant(Callable<T> call) throws Exception {
        return TenantContext.callWith(new TenantContext(tenant, null, null, "t", null), call);
    }
}
