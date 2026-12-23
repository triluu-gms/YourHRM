package vn.yourhrm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.sql.Date;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.core.api.CompanyGroupProvisioning;
import vn.yourhrm.core.internal.application.DelegationService;
import vn.yourhrm.core.internal.application.WorkflowReresolutionService;
import vn.yourhrm.core.internal.application.WorkflowSlaService;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.workflow.api.WorkflowEvents.SlaBreached;
import vn.yourhrm.shared.workflow.api.WorkflowEvents.WorkflowCompleted;
import vn.yourhrm.shared.workflow.api.WorkflowService;
import vn.yourhrm.shared.workflow.api.WorkflowService.StartRequest;
import vn.yourhrm.shared.workflow.api.WorkflowService.StartResult;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.RecordedEvents;
import vn.yourhrm.support.TestEmailAdapter;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;
import vn.yourhrm.support.TestProcessTypes;

/**
 * Workflow engine Phase 2 (BR-CORE-051/053/055/057/058/059): designer drafts, step types (FYI, conditional skip,
 * parallel branches with a join, ALL_OF), self-delegation, SLA reminders and breach actions, approver re-resolution
 * and signed one-time e-mail approval links.
 */
class WorkflowP2IT extends IntegrationTest {

    private static final Pattern LINK = Pattern.compile("approval-link#([A-Za-z0-9_.=-]+)");

    @Autowired
    WorkflowService workflow;

    @Autowired
    CompanyGroupProvisioning provisioning;

    @Autowired
    WorkflowSlaService sla;

    @Autowired
    WorkflowReresolutionService reresolution;

    @Autowired
    DelegationService delegations;

    @BeforeAll
    static void processTypes() {
        TestProcessTypes.register(ADMIN);
        // CORE-P2-01/02: the same approval with and without self-approval (as core.REORG / core.ROLE_GRANT register it)
        ADMIN.update("""
                insert into core.process_type (process_type_code, owner_module, name_vi, name_en, condition_fields,
                                               allowed_actions, allows_self_approval)
                values ('att.TEST_SELF', 'att', 'Tự duyệt (test)', 'Self-approval (test)', '[]',
                        ARRAY['APPROVE','COMMENT','REJECT','WITHDRAW'], true),
                       ('att.TEST_NOSELF', 'att', 'Không tự duyệt (test)', 'No self-approval (test)', '[]',
                        ARRAY['APPROVE','COMMENT','REJECT','WITHDRAW'], false)
                on conflict do nothing""");
        // CORE-P2-16: a process type whose approval steps exercise a permission (SoD SAME_ACTOR)
        ADMIN.update("""
                insert into core.process_type (process_type_code, owner_module, name_vi, name_en, condition_fields,
                                               allowed_actions, approval_permission)
                values ('att.TEST_SOD', 'att', 'Phân tách nhiệm vụ (test)', 'Segregation of duties (test)', '[]',
                        ARRAY['APPROVE','COMMENT','REJECT','WITHDRAW'], 'core.role_assignment.view')
                on conflict do nothing""");
    }

    record World(UUID tenant, UUID le, TestFixtures.OrgUnit root, TestFixtures.OrgUnit sales, TestUser owner,
            TestUser director, TestUser manager, TestUser employee, TestUser hr) {
    }

    private World world(String name) throws Exception {
        UUID tenant = FIX.tenant(name);
        TenantContext.callWith(new TenantContext(tenant, null, null, "t", null), provisioning::provision);
        TestUser owner = FIX.user(tenant, "owner@test.local");
        FIX.assign(owner, ADMIN.queryForObject("select id from core.role where tenant_id = ? and code = 'TENANT_OWNER'",
                UUID.class, tenant), "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        UUID le = FIX.legalEntity(tenant, "LE");
        TestUser director = FIX.user(tenant, "director@test.local");
        TestUser manager = FIX.user(tenant, "manager@test.local");
        TestUser employee = FIX.user(tenant, "employee@test.local");
        TestUser hr = FIX.user(tenant, "hr@test.local");
        TestFixtures.OrgUnit root = FIX.orgUnit(tenant, "R", null, le, null, TestFixtures.EPOCH, null);
        TestFixtures.OrgUnit sales = FIX.orgUnit(tenant, "SALES", root, le, null, TestFixtures.EPOCH, null);
        ADMIN.update("update core.org_unit_version set manager_user_id = ? where org_unit_id = ?", director.userId(),
                root.id());
        ADMIN.update("update core.org_unit_version set manager_user_id = ? where org_unit_id = ?", manager.userId(),
                sales.id());
        UUID hrRole = FIX.role(tenant, TestProcessTypes.HR_ROLE, false, "core.org_unit.view", "core.workflow.view");
        FIX.assign(hr, hrRole, "LEGAL_ENTITY", List.of(le), true, TestFixtures.EPOCH, null);
        return new World(tenant, le, root, sales, owner, director, manager, employee, hr);
    }

    private static <T> T as(TestUser user, Callable<T> call) throws Exception {
        return TenantContext.callWith(new TenantContext(user.tenantId(), user.userId(), user.identityId().toString(),
                "t", "vi-VN"), call);
    }

    private StartResult submit(World w, TestUser requester, String processType, UUID subject) throws Exception {
        return as(requester, () -> workflow.start(new StartRequest(processType, "att.leave_request", subject, 3,
                "key-" + subject, null, null, w.le(), w.sales().id(), null, null,
                Map.of("days", 2, "from", "2026-12-01"), Map.of("leaveType", "ANNUAL"), Map.of())));
    }

    private ResultActions act(TestUser user, UUID taskId, String body) throws Exception {
        return mvc.perform(post("/api/v1/core/workflow/tasks/" + taskId + "/actions").with(as(user))
                .contentType(MediaType.APPLICATION_JSON).content(body).header("User-Agent", "JUnit"));
    }

    private ResultActions postJson(TestUser user, String url, String body) throws Exception {
        return mvc.perform(post(url).with(as(user)).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    /** The pending task of {@code instanceId} held by {@code user}. */
    private static UUID pending(UUID instanceId, TestUser user) {
        return ADMIN.queryForObject("""
                select id from core.workflow_task
                 where workflow_instance_id = ? and assignee_user_id = ? and status = 'PENDING'""",
                UUID.class, instanceId, user.userId());
    }

    private static List<String> pendingAssignees(UUID instanceId) {
        return ADMIN.queryForList("""
                select assignee_user_id::text from core.workflow_task
                 where workflow_instance_id = ? and status = 'PENDING' order by assignee_user_id""",
                String.class, instanceId);
    }

    private static String instanceStatus(UUID instanceId) {
        return ADMIN.queryForObject("select status from core.workflow_instance where id = ?", String.class, instanceId);
    }

    private static List<String> trail(UUID instanceId) {
        return ADMIN.queryForList("""
                select action from core.workflow_action_log where workflow_instance_id = ? order by occurred_at, id""",
                String.class, instanceId);
    }

    private static LocalDate today() {
        return LocalDate.now(ZoneId.of("Asia/Ho_Chi_Minh"));
    }

    private static String user(TestUser u) {
        return "{\"type\":\"USER\",\"params\":{\"userId\":\"" + u.userId() + "\"}}";
    }

    // ---------------------------------------------------------------------------------------------------------------

    @Test
    void aDraftWithFyiSkipParallelAndAllOfStepsIsPreviewedPublishedAndRun() throws Exception {
        World w = world("wf2-steps");
        String steps = """
                [{"allowReturn":false,"stepKey":"info","nameVi":"Thông báo","resolver":%s,"stepType":"FYI"},
                 {"allowReturn":false,"stepKey":"owner","nameVi":"Chủ sở hữu","resolver":%s,
                  "skipIf":[{"field":"leaveType","op":"EQ","values":["ANNUAL"]}]},
                 {"allowReturn":false,"stepKey":"par","nameVi":"Song song","stepType":"PARALLEL","branches":[
                    {"branchKey":"a","nameVi":"Nhánh A","steps":[{"allowReturn":false,"stepKey":"a1","nameVi":"QL","resolver":%s}]},
                    {"branchKey":"b","nameVi":"Nhánh B","steps":[{"allowReturn":false,"stepKey":"b1","nameVi":"NS","resolver":%s},
                                                                  {"allowReturn":false,"stepKey":"b2","nameVi":"GĐ","resolver":%s}]}]},
                 {"allowReturn":false,"stepKey":"all","nameVi":"Cùng duyệt","stepType":"ALL_OF","resolver":%s,"extraResolvers":[%s]}]"""
                .formatted(user(w.director()), user(w.owner()), user(w.manager()), user(w.hr()), user(w.director()),
                        user(w.manager()), user(w.hr()));

        // invalid designs are refused with a reason
        postJson(w.owner(), "/api/v1/core/workflow-definitions/drafts", """
                {"processTypeCode":"att.TEST_LEAVE","code":"BAD","nameVi":"x",
                 "steps":[{"allowReturn":false,"stepKey":"p","nameVi":"P","stepType":"PARALLEL","branches":[
                   {"branchKey":"a","nameVi":"A","steps":[{"allowReturn":false,"stepKey":"a1","nameVi":"A1","resolver":%s}]}]}]}"""
                .formatted(user(w.hr()))).andExpect(status().isUnprocessableContent());

        // preview: who would approve a sample request today (nothing stored)
        postJson(w.owner(), "/api/v1/core/workflow-definitions/preview", """
                {"processTypeCode":"att.TEST_LEAVE","steps":%s,"requesterUserId":"%s","legalEntityId":"%s",
                 "orgUnitId":"%s","conditionValues":{"leaveType":"ANNUAL"}}"""
                .formatted(steps, w.employee().userId(), w.le(), w.sales().id()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.error").doesNotExist())
                .andExpect(jsonPath("$.chain[1].via").value("SKIPPED"))
                .andExpect(jsonPath("$.chain[2].branches[1].steps[1].approvers[0]").value(w.director().userId().toString()));

        // a draft is stored without running; publishing it from a date makes it the live version
        String draft = postJson(w.owner(), "/api/v1/core/workflow-definitions/drafts", """
                {"processTypeCode":"att.TEST_LEAVE","code":"LEAVE-P2","nameVi":"Nghỉ phép P2","steps":%s}"""
                .formatted(steps)).andExpect(status().isOk())
                .andExpect(jsonPath("$.versions[0].status").value("DRAFT"))
                .andReturn().getResponse().getContentAsString();
        String definitionId = JsonPath.read(draft, "$.id");
        String versionId = JsonPath.read(draft, "$.versions[0].id");
        postJson(w.owner(), "/api/v1/core/workflow-definitions/" + definitionId + "/versions/" + versionId + "/publish",
                "{\"validFrom\":\"2020-01-01\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.versions[0].status").value("PUBLISHED"));
        mvc.perform(delete("/api/v1/core/workflow-definitions/" + definitionId + "/versions/" + versionId)
                .with(as(w.owner()))).andExpect(status().isConflict()); // a published version is not a draft

        StartResult r = submit(w, w.employee(), TestProcessTypes.LEAVE, UUID.randomUUID());
        UUID id = r.instanceId();
        // FYI went out and did not block; the owner step was skipped by its condition; both branches opened
        assertThat(pendingAssignees(id)).containsExactlyInAnyOrder(w.director().userId().toString(),
                w.manager().userId().toString(), w.hr().userId().toString());
        assertThat(trail(id)).contains("SKIP");
        mvc.perform(get("/api/v1/core/workflow/tasks").with(as(w.director())))
                .andExpect(jsonPath("$[0].stepType").value("FYI"));

        // the FYI reader acknowledges (APPROVE becomes ACKNOWLEDGE); rejecting an FYI is refused
        UUID fyi = pending(id, w.director());
        act(w.director(), fyi, "{\"action\":\"REJECT\",\"comment\":\"x\"}").andExpect(status().isUnprocessableContent());
        act(w.director(), fyi, "{\"action\":\"APPROVE\"}").andExpect(status().isNoContent());
        assertThat(trail(id)).contains("ACKNOWLEDGE");

        // branch A ends; the join waits for branch B (two steps)
        act(w.manager(), pending(id, w.manager()), "{\"action\":\"APPROVE\"}").andExpect(status().isNoContent());
        assertThat(pendingAssignees(id)).containsExactly(w.hr().userId().toString());
        act(w.hr(), pending(id, w.hr()), "{\"action\":\"APPROVE\"}").andExpect(status().isNoContent());
        assertThat(pendingAssignees(id)).containsExactly(w.director().userId().toString());
        assertThat(ADMIN.queryForObject("""
                select branch_key || ':' || branch_step_no from core.workflow_task
                 where workflow_instance_id = ? and status = 'PENDING'""", String.class, id)).isEqualTo("b:2");
        act(w.director(), pending(id, w.director()), "{\"action\":\"APPROVE\"}").andExpect(status().isNoContent());

        // ALL_OF: both must approve
        assertThat(pendingAssignees(id)).containsExactlyInAnyOrder(w.manager().userId().toString(),
                w.hr().userId().toString());
        act(w.manager(), pending(id, w.manager()), "{\"action\":\"APPROVE\"}").andExpect(status().isNoContent());
        assertThat(instanceStatus(id)).isEqualTo("IN_PROGRESS");
        act(w.hr(), pending(id, w.hr()), "{\"action\":\"APPROVE\"}").andExpect(status().isNoContent());
        assertThat(instanceStatus(id)).isEqualTo("APPROVED");

        // one rejection in an ALL_OF step rejects the request
        StartResult r2 = submit(w, w.employee(), TestProcessTypes.LEAVE, UUID.randomUUID());
        for (TestUser u : List.of(w.director(), w.manager(), w.hr(), w.director())) {
            act(u, pending(r2.instanceId(), u), "{\"action\":\"APPROVE\"}").andExpect(status().isNoContent());
        }
        act(w.hr(), pending(r2.instanceId(), w.hr()), "{\"action\":\"REJECT\",\"comment\":\"Không đủ người\"}")
                .andExpect(status().isNoContent());
        assertThat(instanceStatus(r2.instanceId())).isEqualTo("REJECTED");
        assertThat(pendingAssignees(r2.instanceId())).isEmpty();
    }

    @Test
    void aSelfDelegationMovesPendingAndNewTasksAndRevokingGivesThemBack() throws Exception {
        World w = world("wf2-deleg");
        StartResult before = submit(w, w.employee(), TestProcessTypes.OVERTIME, UUID.randomUUID());
        assertThat(pendingAssignees(before.instanceId())).containsExactly(w.manager().userId().toString());

        postJson(w.manager(), "/api/v1/core/workflow/delegations", """
                {"delegateUserId":"%s","includePending":false,"validFrom":"%s"}"""
                .formatted(w.manager().userId(), today())).andExpect(status().isUnprocessableContent());
        postJson(w.manager(), "/api/v1/core/workflow/delegations", """
                {"delegateUserId":"%s","includePending":true,"validFrom":"%s","validTo":"%s",
                 "processTypeCodes":["att.TEST_OT"],"reason":"Nghỉ phép"}"""
                .formatted(w.hr().userId(), today(), today().plusDays(10)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.current").value(true));
        // an overlapping delegation is refused
        postJson(w.manager(), "/api/v1/core/workflow/delegations", """
                {"delegateUserId":"%s","includePending":false,"validFrom":"%s"}"""
                .formatted(w.director().userId(), today().plusDays(2))).andExpect(status().isConflict());

        // the pending task moved to the delegate, a new one goes there directly
        assertThat(pendingAssignees(before.instanceId())).containsExactly(w.hr().userId().toString());
        StartResult after = submit(w, w.employee(), TestProcessTypes.OVERTIME, UUID.randomUUID());
        assertThat(ADMIN.queryForMap("""
                select assignee_user_id::text as assignee, original_assignee_user_id::text as original, assigned_via
                  from core.workflow_task where workflow_instance_id = ? and status = 'PENDING'""", after.instanceId()))
                .containsEntry("assignee", w.hr().userId().toString())
                .containsEntry("original", w.manager().userId().toString())
                .containsEntry("assigned_via", "DELEGATION");
        mvc.perform(get("/api/v1/core/workflow/tasks").with(as(w.hr())))
                .andExpect(jsonPath("$[*].onBehalfOfName", hasItem("manager@test.local")));
        mvc.perform(get("/api/v1/core/workflow/tasks").with(as(w.manager())))
                .andExpect(jsonPath("$[*].delegatedToName", hasItem("hr@test.local")));

        // the delegate acts on behalf of the delegator; the delegator can still act himself
        act(w.hr(), pending(before.instanceId(), w.hr()), "{\"action\":\"APPROVE\"}").andExpect(status().isNoContent());
        assertThat(ADMIN.queryForObject("""
                select on_behalf_of_user_id from core.workflow_action_log
                 where workflow_instance_id = ? and action = 'APPROVE'""", UUID.class, before.instanceId()))
                .isEqualTo(w.manager().userId());
        act(w.manager(), pending(after.instanceId(), w.hr()), "{\"action\":\"APPROVE\"}")
                .andExpect(status().isNoContent());
        assertThat(instanceStatus(after.instanceId())).isEqualTo("APPROVED");

        // revoking gives the still-pending tasks back
        StartResult third = submit(w, w.employee(), TestProcessTypes.OVERTIME, UUID.randomUUID());
        assertThat(pendingAssignees(third.instanceId())).containsExactly(w.hr().userId().toString());
        String mine = mvc.perform(get("/api/v1/core/workflow/delegations/mine").with(as(w.manager())))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String delegationId = JsonPath.read(mine, "$[0].id");
        postJson(w.hr(), "/api/v1/core/workflow/delegations/" + delegationId + "/revoke", "")
                .andExpect(status().isNotFound()); // only the delegator
        postJson(w.manager(), "/api/v1/core/workflow/delegations/" + delegationId + "/revoke", "")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("REVOKED"));
        assertThat(pendingAssignees(third.instanceId())).containsExactly(w.manager().userId().toString());
        assertThat(trail(third.instanceId())).contains("DELEGATE");
        // CORE-P2-10: the delegator is told the tasks are back
        assertThat(returnedNotifications(w, UUID.fromString(delegationId))).isOne();

        // the end of the period gives them back too, with the same notice
        String second = postJson(w.manager(), "/api/v1/core/workflow/delegations", """
                {"delegateUserId":"%s","includePending":true,"validFrom":"%s","validTo":"%s"}"""
                .formatted(w.hr().userId(), today(), today().plusDays(3)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID secondId = UUID.fromString(JsonPath.read(second, "$.id"));
        assertThat(pendingAssignees(third.instanceId())).containsExactly(w.hr().userId().toString());
        ADMIN.update("update core.approval_delegation set valid_from = ?, valid_to = ? where id = ?",
                Date.valueOf(today().minusDays(2)), Date.valueOf(today()), secondId);
        TenantContext.runWith(new TenantContext(w.tenant(), null, null, "t", null),
                () -> delegations.housekeeping());
        assertThat(pendingAssignees(third.instanceId())).containsExactly(w.manager().userId().toString());
        assertThat(returnedNotifications(w, secondId)).isOne();
    }

    private static int returnedNotifications(World w, UUID delegationId) {
        return ADMIN.queryForObject("""
                select count(*) from core.notification where tenant_id = ? and recipient_user_id = ?
                   and event_code = 'core.DelegationTasksReturned' and source_ref_id = ?""", Integer.class,
                w.tenant(), w.manager().userId(), delegationId);
    }

    /** CORE-P2-14: quiet hours hold an ordinary approval e-mail, but not one for a task with an SLA. */
    @Test
    void quietHoursHoldWorkflowMailOnlyWhenTheTaskHasNoSla() throws Exception {
        World w = world("wf2-quiet");
        postJson(w.owner(), "/api/v1/core/workflow-definitions", """
                {"processTypeCode":"att.TEST_OT","code":"OT-SLA","nameVi":"OT có SLA","validFrom":"2020-01-01",
                 "steps":[{"stepKey":"lm","nameVi":"QL","resolver":{"type":"LINE_MANAGER"},"allowReturn":true,
                           "slaHours":8,"onBreach":"ESCALATE"}]}""")
                .andExpect(status().isCreated());
        ADMIN.update("update core.user_account set email = 'quiet-mgr@acme.vn' where id = ?", w.manager().userId());
        java.time.LocalTime now = java.time.LocalTime.now(ZoneId.of("Asia/Ho_Chi_Minh"))
                .truncatedTo(java.time.temporal.ChronoUnit.MINUTES);
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .put("/api/v1/core/me/notification-preferences").with(as(w.manager()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"settings\":{\"quietFrom\":\"%s\",\"quietTo\":\"%s\",\"digestTime\":\"08:00\"}}"
                                .formatted(now.minusHours(1), now.plusHours(2))))
                .andExpect(status().isOk());

        StartResult withSla = submit(w, w.employee(), TestProcessTypes.OVERTIME, UUID.randomUUID());
        StartResult plain = submit(w, w.employee(), TestProcessTypes.LEAVE, UUID.randomUUID());
        UUID slaTask = pending(withSla.instanceId(), w.manager());
        UUID plainTask = pending(plain.instanceId(), w.manager());
        assertThat(ADMIN.queryForObject("select due_at is null from core.workflow_task where id = ?", Boolean.class,
                plainTask)).isTrue();

        String scheduledFor = """
                select d.scheduled_for is not null from core.notification_delivery d
                  join core.notification n on n.tenant_id = d.tenant_id and n.id = d.notification_id
                 where n.source_ref_id = ? and n.event_code = 'core.WorkflowTaskAssigned' and d.channel = 'EMAIL'""";
        assertThat(ADMIN.queryForObject(scheduledFor, Boolean.class, slaTask)).isFalse();   // sent at once
        assertThat(ADMIN.queryForObject(scheduledFor, Boolean.class, plainTask)).isTrue();  // waits for quiet end
        assertThat(TestEmailAdapter.sentTo("quiet-mgr@acme.vn")).hasSize(1);
    }

    @Test
    void theSlaJobRemindsAndAppliesTheBreachAction() throws Exception {
        World w = world("wf2-sla");
        // overtime: auto-reject after 8 working hours, reminder after 4
        postJson(w.owner(), "/api/v1/core/workflow-definitions", """
                {"processTypeCode":"att.TEST_OT","code":"OT-SLA","nameVi":"OT có SLA","validFrom":"2020-01-01",
                 "steps":[{"stepKey":"lm","nameVi":"QL","resolver":{"type":"LINE_MANAGER"},"allowReturn":true,
                           "slaHours":8,"reminderHours":[4],"onBreach":"AUTO_REJECT"}]}""")
                .andExpect(status().isCreated());
        // leave: escalate to the manager above after 8 working hours
        postJson(w.owner(), "/api/v1/core/workflow-definitions", """
                {"processTypeCode":"att.TEST_LEAVE","code":"LEAVE-SLA","nameVi":"Phép có SLA","validFrom":"2020-01-01",
                 "steps":[{"stepKey":"lm","nameVi":"QL","resolver":{"type":"LINE_MANAGER"},"allowReturn":true,
                           "slaHours":8,"onBreach":"ESCALATE"}]}""")
                .andExpect(status().isCreated());
        // AUTO_APPROVE is refused for a process type that does not allow it
        postJson(w.owner(), "/api/v1/core/workflow-definitions", """
                {"processTypeCode":"att.TEST_OT","code":"OT-AUTO","nameVi":"x","validFrom":"2021-01-01",
                 "steps":[{"allowReturn":false,"stepKey":"lm","nameVi":"QL","resolver":{"type":"LINE_MANAGER"},
                           "slaHours":8,"onBreach":"AUTO_APPROVE"}]}""")
                .andExpect(status().isUnprocessableContent());

        StartResult ot = submit(w, w.employee(), TestProcessTypes.OVERTIME, UUID.randomUUID());
        StartResult leave = submit(w, w.employee(), TestProcessTypes.LEAVE, UUID.randomUUID());
        assertThat(ADMIN.queryForObject("select count(*) from core.workflow_task where workflow_instance_id in (?, ?) "
                + "and due_at is not null", Integer.class, ot.instanceId(), leave.instanceId())).isEqualTo(2);
        Instant created = ADMIN.queryForObject("select created_at from core.workflow_task where workflow_instance_id = ?",
                java.sql.Timestamp.class, ot.instanceId()).toInstant();

        // nothing is due right away
        WorkflowSlaService.RunResult none = as(w.owner(), () -> sla.run(created.plusSeconds(60)));
        assertThat(none.reminders() + none.breaches()).isZero();

        // two weeks later: the reminder is sent, then the breach action runs (each once)
        Instant later = created.plus(Duration.ofDays(14));
        WorkflowSlaService.RunResult run = as(w.owner(), () -> sla.run(later));
        assertThat(run.failures()).isZero();
        assertThat(run.reminders()).isEqualTo(1);
        assertThat(run.breaches()).isEqualTo(2);
        assertThat(instanceStatus(ot.instanceId())).isEqualTo("REJECTED");
        assertThat(trail(ot.instanceId())).contains("REMIND", "AUTO_REJECT");
        assertThat(ADMIN.queryForMap("""
                select assignee_user_id::text as assignee, assigned_via, escalation_level
                  from core.workflow_task where workflow_instance_id = ? and status = 'PENDING'""", leave.instanceId()))
                .containsEntry("assignee", w.director().userId().toString())
                .containsEntry("assigned_via", "ESCALATION");
        assertThat(trail(leave.instanceId())).contains("ESCALATE");
        assertThat(RecordedEvents.of(SlaBreached.class)).extracting(SlaBreached::instanceId)
                .contains(ot.instanceId(), leave.instanceId());
        assertThat(as(w.owner(), () -> sla.run(later)).breaches()).isZero(); // re-runnable

        // the SLA report counts the breaches
        mvc.perform(get("/api/v1/core/workflow/console/sla?from=" + today().minusDays(1) + "&to=" + today().plusDays(1))
                .with(as(w.owner()))).andExpect(status().isOk());
    }

    @Test
    void openStepsAreReResolvedAfterAnOrgChange() throws Exception {
        World w = world("wf2-reresolve");
        String draft = postJson(w.owner(), "/api/v1/core/workflow-definitions/drafts", """
                {"processTypeCode":"att.TEST_OT","code":"OT-RR","nameVi":"OT","reresolveOnOrgChange":true,
                 "steps":[{"stepKey":"lm","nameVi":"QL","resolver":{"type":"LINE_MANAGER"},"allowReturn":true}]}""")
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        postJson(w.owner(), "/api/v1/core/workflow-definitions/" + JsonPath.read(draft, "$.id") + "/versions/"
                + JsonPath.read(draft, "$.versions[0].id") + "/publish", "{\"validFrom\":\"2020-01-01\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.versions[0].reresolveOnOrgChange").value(true));

        StartResult r = submit(w, w.employee(), TestProcessTypes.OVERTIME, UUID.randomUUID());
        assertThat(pendingAssignees(r.instanceId())).containsExactly(w.manager().userId().toString());

        // the unit gets a new manager: the console re-resolves the open step
        ADMIN.update("update core.org_unit_version set manager_user_id = ? where org_unit_id = ?", w.hr().userId(),
                w.sales().id());
        postJson(w.owner(), "/api/v1/core/workflow/instances/" + r.instanceId() + "/reresolve",
                "{\"reason\":\"Đổi quản lý\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.result").value("CHANGED"));
        assertThat(pendingAssignees(r.instanceId())).containsExactly(w.hr().userId().toString());
        postJson(w.owner(), "/api/v1/core/workflow/instances/" + r.instanceId() + "/reresolve",
                "{\"reason\":\"lần 2\"}").andExpect(jsonPath("$.result").value("UNCHANGED"));

        // the restructuring hook (Dev1 reorg) re-resolves every open request under the changed units
        ADMIN.update("update core.org_unit_version set manager_user_id = ? where org_unit_id = ?",
                w.director().userId(), w.sales().id());
        List<WorkflowReresolutionService.Outcome> out = as(w.owner(),
                () -> reresolution.onOrgRestructured(List.of(w.root().id()), "Tái cơ cấu"));
        assertThat(out).extracting(WorkflowReresolutionService.Outcome::result).containsExactly("CHANGED");
        assertThat(pendingAssignees(r.instanceId())).containsExactly(w.director().userId().toString());
        assertThat(trail(r.instanceId())).contains("RERESOLVE");
    }

    @Test
    void anEmailLinkApprovesOnceWithoutSigningIn() throws Exception {
        World w = world("wf2-link");
        String mail = "mgr-" + w.tenant() + "@acme.vn";
        ADMIN.update("update core.user_account set email = ? where id = ?", mail, w.manager().userId());
        StartResult r = submit(w, w.employee(), TestProcessTypes.OVERTIME, UUID.randomUUID());
        String token = linkFor(w, mail);

        mvc.perform(post("/api/v1/core/workflow-links/open").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"" + token + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("PENDING"))
                .andExpect(jsonPath("$.requesterName").value("employee@test.local"))
                .andExpect(jsonPath("$.actions", contains("APPROVE", "REJECT")));
        // a tampered token tells nothing
        String tampered = token.substring(0, token.length() - 2) + (token.endsWith("A") ? "BB" : "AA");
        mvc.perform(post("/api/v1/core/workflow-links/open").contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"" + tampered + "\"}")).andExpect(status().isUnauthorized());
        // a link cannot return or forward
        mvc.perform(post("/api/v1/core/workflow-links/act").contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"" + token + "\",\"action\":\"RETURN\"}")).andExpect(status().isUnprocessableContent());

        mvc.perform(post("/api/v1/core/workflow-links/act").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"" + token + "\",\"action\":\"APPROVE\",\"comment\":\"OK qua e-mail\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.state").value("DECIDED"));
        assertThat(instanceStatus(r.instanceId())).isEqualTo("APPROVED");
        assertThat(ADMIN.queryForMap("""
                select actor_user_id::text as actor, channel from core.workflow_action_log
                 where workflow_instance_id = ? and action = 'APPROVE'""", r.instanceId()))
                .containsEntry("actor", w.manager().userId().toString()).containsEntry("channel", "EMAIL_LINK");
        // one use only
        mvc.perform(post("/api/v1/core/workflow-links/act").contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"" + token + "\",\"action\":\"APPROVE\"}")).andExpect(status().isUnauthorized());

        // a process type that needs step-up cannot be decided through a link
        StartResult r2 = submit(w, w.employee(), TestProcessTypes.OVERTIME, UUID.randomUUID());
        String token2 = linkFor(w, mail);
        ADMIN.update("update core.process_type set requires_step_up = true where process_type_code = 'att.TEST_OT'");
        try {
            mvc.perform(post("/api/v1/core/workflow-links/act").contentType(MediaType.APPLICATION_JSON)
                            .content("{\"token\":\"" + token2 + "\",\"action\":\"APPROVE\"}"))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("step-up-required"));
        } finally {
            ADMIN.update("update core.process_type set requires_step_up = false where process_type_code = 'att.TEST_OT'");
        }
        // a task decided in the app can no longer be decided through its link
        act(w.manager(), pending(r2.instanceId(), w.manager()), "{\"action\":\"REJECT\",\"comment\":\"Không\"}")
                .andExpect(status().isNoContent());
        mvc.perform(post("/api/v1/core/workflow-links/act").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"" + token2 + "\",\"action\":\"APPROVE\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("task-not-pending"));
        mvc.perform(post("/api/v1/core/workflow-links/open").contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"" + token2 + "\"}")).andExpect(jsonPath("$.state").value("DECIDED"));

        mvc.perform(get("/api/v1/core/workflow/channels").with(as(w.employee())))
                .andExpect(jsonPath("$", hasItem("EMAIL_LINK")));
    }

    @Test
    void aTenantOwnerSelfApprovesOnlyWhereTheProcessTypeAllowsIt() throws Exception {
        World w = world("wf2-self");
        String steps = """
                [{"stepKey":"owner","nameVi":"Chủ sở hữu","allowReturn":false,
                  "resolver":{"type":"ROLE_IN_SCOPE","params":{"roleCode":"TENANT_OWNER"}}},
                 {"stepKey":"owner2","nameVi":"Chủ sở hữu xác nhận","allowReturn":false,"stepType":"ALL_OF",
                  "resolver":{"type":"ROLE_IN_SCOPE","params":{"roleCode":"TENANT_OWNER"}}}]""";
        for (String type : List.of("att.TEST_SELF", "att.TEST_NOSELF")) {
            postJson(w.owner(), "/api/v1/core/workflow-definitions", """
                    {"processTypeCode":"%s","code":"%s","nameVi":"Owner","validFrom":"2020-01-01","steps":%s}"""
                    .formatted(type, type.substring(4), steps)).andExpect(status().isCreated());
        }

        // option ON + the owner submits: every owner step is approved at once by the owner, the request is APPROVED
        StartResult own = submit(w, w.owner(), "att.TEST_SELF", UUID.randomUUID());
        assertThat(own.status()).isEqualTo("APPROVED");
        assertThat(instanceStatus(own.instanceId())).isEqualTo("APPROVED");
        assertThat(trail(own.instanceId())).containsSubsequence("SUBMIT", "SELF_APPROVE", "SELF_APPROVE", "COMPLETE");
        assertThat(ADMIN.queryForList("""
                select actor_user_id from core.workflow_action_log where workflow_instance_id = ? and action = 'SELF_APPROVE'""",
                UUID.class, own.instanceId())).containsOnly(w.owner().userId());
        assertThat(ADMIN.queryForObject("""
                select count(*) from core.workflow_task where workflow_instance_id = ? and status = 'COMPLETED'
                   and outcome = 'APPROVED' and acted_by_user_id = ?""", Integer.class, own.instanceId(),
                w.owner().userId())).isEqualTo(2);
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where tenant_id = ? and action = 'WORKFLOW_SELF_APPROVE'
                   and object_id = ? and actor_id = ?""", Integer.class, w.tenant(), own.instanceId(),
                w.owner().userId())).isEqualTo(2);
        assertThat(RecordedEvents.of(WorkflowCompleted.class)).filteredOn(e -> e.instanceId().equals(own.instanceId()))
                .singleElement().satisfies(e -> {
                    assertThat(e.outcome()).isEqualTo("APPROVED");
                    assertThat(e.history()).isNotEmpty();
                });
        assertThat(ADMIN.queryForObject("select outcome from core.workflow_callback where workflow_instance_id = ?",
                String.class, own.instanceId())).isEqualTo("APPROVED");
        mvc.perform(get("/api/v1/core/workflow/instances/" + own.instanceId()).with(as(w.owner())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.trail[*].action", hasItem("SELF_APPROVE")))
                .andExpect(jsonPath("$.approverChain[0].via").value("SELF"));

        // option ON + somebody else submits: the owner gets a normal task
        StartResult other = submit(w, w.employee(), "att.TEST_SELF", UUID.randomUUID());
        assertThat(other.status()).isEqualTo("IN_PROGRESS");
        assertThat(pendingAssignees(other.instanceId())).containsExactly(w.owner().userId().toString());
        assertThat(trail(other.instanceId())).doesNotContain("SELF_APPROVE");

        // option OFF + the owner submits: P1 rule, the requester never approves their own request
        StartResult off = submit(w, w.owner(), "att.TEST_NOSELF", UUID.randomUUID());
        assertThat(instanceStatus(off.instanceId())).isNotEqualTo("APPROVED");
        assertThat(trail(off.instanceId())).doesNotContain("SELF_APPROVE");
        assertThat(pendingAssignees(off.instanceId())).doesNotContain(w.owner().userId().toString());
    }

    /**
     * CORE-P2-16: the first step exercises the process type's permission, the second its own; a SAME_ACTOR rule
     * (BLOCK) bars one person from both. Whoever approved the first step is kept out of the second; with nobody left
     * the definition's fallback (ESCALATE_UP) applies. Without a rule nothing changes.
     */
    @Test
    void sameActorSodKeepsTheFirstApproverOutOfTheConflictingStep() throws Exception {
        World w = world("wf2-sod");
        String pool = """
                [{"stepKey":"check","nameVi":"Kiểm tra","allowReturn":false,"resolver":%s},
                 {"stepKey":"approve","nameVi":"Phê duyệt","allowReturn":false,"permission":"core.role_assignment.create",
                  "resolver":%s,"extraResolvers":[%s]}]""".formatted(user(w.manager()), user(w.manager()), user(w.hr()));
        postJson(w.owner(), "/api/v1/core/workflow-definitions", """
                {"processTypeCode":"att.TEST_SOD","code":"TEST_SOD","nameVi":"SoD","validFrom":"2020-01-01",
                 "onResolverFailure":"ESCALATE_UP","steps":%s}""".formatted(pool)).andExpect(status().isCreated());

        // no rule yet: the manager approves the first step and is still an approver of the second
        StartResult free = submit(w, w.employee(), "att.TEST_SOD", UUID.randomUUID());
        act(w.manager(), pending(free.instanceId(), w.manager()), "{\"action\":\"APPROVE\"}")
                .andExpect(status().isNoContent());
        assertThat(pendingAssignees(free.instanceId())).contains(w.manager().userId().toString());

        ADMIN.update("""
                insert into core.sod_rule (tenant_id, code, name, rule_type, permission_code_a, permission_code_b,
                                           process_type_code, enforcement)
                values (?, 'SOD_TEST', 'Kiểm tra khác người duyệt', 'SAME_ACTOR', 'core.role_assignment.view',
                        'core.role_assignment.create', 'att.TEST_SOD', 'BLOCK')""", w.tenant());

        // pool step: the manager is kept out, HR alone gets the second step
        StartResult a = submit(w, w.employee(), "att.TEST_SOD", UUID.randomUUID());
        act(w.manager(), pending(a.instanceId(), w.manager()), "{\"action\":\"APPROVE\"}")
                .andExpect(status().isNoContent());
        assertThat(pendingAssignees(a.instanceId())).containsExactly(w.hr().userId().toString());
        assertThat(trail(a.instanceId())).contains("SOD_EXCLUDE");
        assertThat(ADMIN.queryForList("""
                select permission_code from core.workflow_task where workflow_instance_id = ? order by step_no""",
                String.class, a.instanceId()))
                .containsExactly("core.role_assignment.view", "core.role_assignment.create");

        // single-approver step: the same manager on both steps is not folded into one; the fallback escalates
        String single = """
                [{"stepKey":"check","nameVi":"Kiểm tra","allowReturn":false,"resolver":%s},
                 {"stepKey":"approve","nameVi":"Phê duyệt","allowReturn":false,"permission":"core.role_assignment.create",
                  "resolver":%s}]""".formatted(user(w.manager()), user(w.manager()));
        postJson(w.owner(), "/api/v1/core/workflow-definitions", """
                {"processTypeCode":"att.TEST_SOD","code":"TEST_SOD","nameVi":"SoD","validFrom":"%s",
                 "onResolverFailure":"ESCALATE_UP","steps":%s}""".formatted(today(), single))
                .andExpect(status().isCreated());
        StartResult b = submit(w, w.employee(), "att.TEST_SOD", UUID.randomUUID());
        act(w.manager(), pending(b.instanceId(), w.manager()), "{\"action\":\"APPROVE\"}")
                .andExpect(status().isNoContent());
        assertThat(pendingAssignees(b.instanceId())).containsExactly(w.director().userId().toString());
        assertThat(ADMIN.queryForObject("""
                select assigned_via from core.workflow_task where workflow_instance_id = ? and status = 'PENDING'""",
                String.class, b.instanceId())).isEqualTo("FALLBACK");
        act(w.director(), pending(b.instanceId(), w.director()), "{\"action\":\"APPROVE\"}")
                .andExpect(status().isNoContent());
        assertThat(instanceStatus(b.instanceId())).isEqualTo("APPROVED");
    }

    /** The approval-link token of the last task e-mail sent to {@code address} in this world. */
    private static String linkFor(World w, String address) {
        List<TestEmailAdapter.Sent> sent = TestEmailAdapter.sentTo(address).stream()
                .filter(s -> s.tenantId().equals(w.tenant())).toList();
        assertThat(sent).isNotEmpty();
        Matcher m = LINK.matcher(sent.getLast().body());
        assertThat(m.find()).as("approval link in %s", sent.getLast().body()).isTrue();
        return m.group(1);
    }
}
