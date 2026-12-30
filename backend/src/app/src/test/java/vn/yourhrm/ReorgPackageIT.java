package vn.yourhrm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.sql.Date;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.core.api.OrgUnitMembers.Member;
import vn.yourhrm.core.api.PositionHolders.Holder;
import vn.yourhrm.payroll.RunFixtures;
import vn.yourhrm.shared.common.bus.BusConsumer;
import vn.yourhrm.shared.common.bus.BusEvent;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.workflow.api.WorkflowService;
import vn.yourhrm.shared.workflow.api.WorkflowService.StartRequest;
import vn.yourhrm.shared.workflow.api.WorkflowService.StartResult;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.OrgPositionTestBeans;
import vn.yourhrm.support.TestFixtures.OrgUnit;
import vn.yourhrm.support.TestFixtures.TestUser;
import vn.yourhrm.support.TestProcessTypes;

/**
 * Restructuring packages (BR-CORE-013..015): draft, mapping, impact dry run, approval through core.REORG, atomic
 * activation, People's mapping result, retro rights and the direct-edit guard.
 */
@Import(OrgPositionTestBeans.class)
class ReorgPackageIT extends IntegrationTest {

    static final LocalDate TODAY = LocalDate.now(ZoneId.of("Asia/Ho_Chi_Minh"));
    static final LocalDate START = LocalDate.of(2026, 1, 1);

    @Autowired
    List<BusConsumer> consumers;

    @Autowired
    JsonMapper json;

    @Autowired
    WorkflowService workflow;

    record World(UUID tenant, TestUser owner, UUID le, OrgUnit root, OrgUnit a, OrgUnit b, UUID jobTitle, UUID type) {
    }

    static World world(String name) {
        UUID tenant = FIX.tenant(name);
        TestUser owner = FIX.owner(tenant);
        UUID le = FIX.legalEntity(tenant, "LE");
        OrgUnit root = FIX.orgUnit(tenant, "ROOT", null, le, null, START, null);
        OrgUnit a = FIX.orgUnit(tenant, "A", root, le, null, START, null);
        OrgUnit b = FIX.orgUnit(tenant, "B", root, le, null, START, null);
        UUID job = Ids.newId();
        ADMIN.update("insert into core.job_title (tenant_id, id, code, name_vi) values (?, ?, 'STAFF', 'Nhân viên')",
                tenant, job);
        UUID type = ADMIN.queryForObject("select id from core.org_unit_type where tenant_id = ? and code = 'UNIT'",
                UUID.class, tenant);
        return new World(tenant, owner, le, root, a, b, job, type);
    }

    UUID position(World w, String code, UUID unit) throws Exception {
        String body = mvc.perform(post("/api/v1/core/positions").with(as(w.owner()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + code + "\",\"validFrom\":\"" + START + "\",\"attributes\":{\"jobTitleId\":\""
                                + w.jobTitle() + "\",\"orgUnitId\":\"" + unit + "\",\"fteBudget\":1,\"status\":\"ACTIVE\"}}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return UUID.fromString(JsonPath.read(body, "$.id"));
    }

    ResultActions createPackage(TestUser user, World w, String code, LocalDate eff) throws Exception {
        return mvc.perform(post("/api/v1/core/reorg-packages").with(as(user)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"" + code + "\",\"name\":\"Tái cơ cấu " + code + "\",\"effectiveDate\":\"" + eff
                        + "\",\"legalEntityId\":\"" + w.le() + "\"}"));
    }

    UUID pkg(TestUser user, World w, String code, LocalDate eff) throws Exception {
        String body = createPackage(user, w, code, eff).andExpect(status().isCreated()).andReturn().getResponse()
                .getContentAsString();
        return UUID.fromString(JsonPath.read(body, "$.id"));
    }

    ResultActions change(TestUser user, UUID pkg, String body) throws Exception {
        return mvc.perform(post("/api/v1/core/reorg-packages/" + pkg + "/changes").with(as(user))
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    static int version(UUID pkg) {
        return ADMIN.queryForObject("select version from core.reorg_package where id = ?", Integer.class, pkg);
    }

    static String pkgStatus(UUID pkg) {
        return ADMIN.queryForObject("select status from core.reorg_package where id = ?", String.class, pkg);
    }

    ResultActions submit(TestUser user, UUID pkg, String retroReason) throws Exception {
        return mvc.perform(post("/api/v1/core/reorg-packages/" + pkg + "/submit").with(as(user))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"retroReason\":" + (retroReason == null ? "null" : "\"" + retroReason + "\"")
                        + ",\"version\":" + version(pkg) + "}"));

    }

    UUID pendingTask(TestUser user) throws Exception {
        String body = mvc.perform(get("/api/v1/core/workflow/tasks").with(as(user)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        List<String> ids = JsonPath.read(body, "$[*].taskId");
        assertThat(ids).hasSize(1);
        return UUID.fromString(ids.getFirst());
    }

    /** A user who may plan and submit packages but is not a Tenant Owner (CORE-P2-01: needs the owner's approval). */
    static TestUser planner(World w) {
        UUID role = FIX.role(w.tenant(), "REORG_PLANNER", false, "core.reorg.view", "core.reorg.manage",
                "core.org_unit.view", "core.position.view");
        TestUser u = FIX.user(w.tenant(), "planner-" + w.tenant().toString().substring(24) + "@test.local");
        FIX.assign(u, role, "TENANT", List.of(), true, START, null);
        return u;
    }

    @Test
    void aMergeIsAnalysedApprovedActivatedAndCompletedByPeople() throws Exception {
        World w = world("reorg-merge");
        UUID pa = position(w, "PA", w.a().id());
        UUID pb = position(w, "PB", w.b().id());
        UUID e1 = UUID.randomUUID();
        OrgPositionTestBeans.MEMBERS.put(w.a().id(), List.of(new Member(e1, UUID.randomUUID(), "E1", "Nguyễn Văn A", pa)));
        OrgPositionTestBeans.HOLDERS.put(pa, List.of(new Holder(e1, "E1", "Nguyễn Văn A", BigDecimal.ONE, "PRIMARY", null)));
        try {
            UUID p = pkg(w.owner(), w, "RO-2026-01", TODAY);
            createPackage(w.owner(), w, "RO-2026-01", TODAY).andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("reorg-code-taken"));

            change(w.owner(), p, "{\"changeType\":\"MERGE\",\"orgUnitId\":\"" + w.a().id() + "\",\"targetOrgUnitId\":\""
                    + w.b().id() + "\"}").andExpect(status().isOk()).andExpect(jsonPath("$.changes", hasSize(1)));
            change(w.owner(), p, "{\"changeType\":\"DISSOLVE\",\"orgUnitId\":\"" + w.a().id() + "\"}")
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("unit-already-closing"));

            // a new unit reserves its code until the change is removed
            String withCreate = change(w.owner(), p, "{\"changeType\":\"CREATE\",\"newParentId\":\"" + w.root().id()
                    + "\",\"attributes\":{\"code\":\"NEWU\",\"nameVi\":\"Đơn vị mới\",\"typeId\":\"" + w.type() + "\"}}")
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            assertThat(ADMIN.queryForObject("select count(*) from core.org_unit where tenant_id = ? and code = 'NEWU'",
                    Integer.class, w.tenant())).isEqualTo(1);
            String createId = JsonPath.read(withCreate, "$.changes[1].id");
            mvc.perform(delete("/api/v1/core/reorg-packages/" + p + "/changes/" + createId).with(as(w.owner())))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.changes", hasSize(1)));
            assertThat(ADMIN.queryForObject("select count(*) from core.org_unit where tenant_id = ? and code = 'NEWU'",
                    Integer.class, w.tenant())).isZero();

            // without mappings the employee of A blocks the package
            mvc.perform(post("/api/v1/core/reorg-packages/" + p + "/impact").with(as(w.owner())))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.valid").value(false))
                    .andExpect(jsonPath("$.affectedEmployees").value(1))
                    .andExpect(jsonPath("$.issues[*].code", hasItem("unmapped-employee")));
            submit(w.owner(), p, null).andExpect(status().isUnprocessableContent())
                    .andExpect(jsonPath("$.code").value("reorg-not-valid"));

            mvc.perform(get("/api/v1/core/reorg-packages/" + p + "/mapping-candidates").with(as(w.owner())))
                    .andExpect(jsonPath("$[0].positions[0].code").value("PA"))
                    .andExpect(jsonPath("$[0].employees[0].employeeNo").value("E1"));
            mvc.perform(post("/api/v1/core/reorg-packages/" + p + "/mappings/auto").with(as(w.owner())))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.mappings", hasSize(2)));
            mvc.perform(post("/api/v1/core/reorg-packages/" + p + "/impact").with(as(w.owner())))
                    .andExpect(jsonPath("$.valid").value(true));
            // the dry run changed nothing
            assertThat(ADMIN.queryForObject("""
                    select count(*) from core.org_unit_version where org_unit_id = ? and valid_to is null""",
                    Integer.class, w.a().id())).isEqualTo(1);

            // submitted by a planner (not a Tenant Owner): it waits for the Tenant Owner's approval
            TestUser planner = planner(w);
            submit(planner, p, null).andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("PENDING_APPROVAL"))
                    .andExpect(jsonPath("$.workflowInstanceId").isNotEmpty());
            mvc.perform(post("/api/v1/core/workflow/tasks/" + pendingTask(w.owner()) + "/actions").with(as(w.owner()))
                            .contentType(MediaType.APPLICATION_JSON).content("{\"action\":\"APPROVE\"}"))
                    .andExpect(status().isNoContent());

            // effective today: activated right after the approval; People still has to move the employee
            assertThat(pkgStatus(p)).isEqualTo("ACTIVATING");
            // A is closed from the effective date (a CLOSED version, like a direct close)
            assertThat(ADMIN.queryForObject("""
                    select status from core.org_unit_version where org_unit_id = ? and valid_from = ?""",
                    String.class, w.a().id(), Date.valueOf(TODAY))).isEqualTo("CLOSED");
            assertThat(ADMIN.queryForObject("""
                    select org_unit_id from core.position_version where position_id = ? and valid_from = ?""",
                    UUID.class, pa, Date.valueOf(TODAY))).isEqualTo(w.b().id());
            assertThat(ADMIN.queryForObject("""
                    select count(*) from core.outbox_event where tenant_id = ? and event_type = 'core.ReorgActivated'""",
                    Integer.class, w.tenant())).isEqualTo(1);
            mvc.perform(get("/api/v1/core/positions?orgUnitId=" + w.b().id()).with(as(w.owner())))
                    .andExpect(jsonPath("$", hasSize(2)));

            deliverMappingCompleted(w, p, 1);
            assertThat(pkgStatus(p)).isEqualTo("ACTIVE");
            mvc.perform(get("/api/v1/core/reorg-packages/" + p).with(as(w.owner())))
                    .andExpect(jsonPath("$.movedCount").value(1))
                    .andExpect(jsonPath("$.changes[0].status").value("APPLIED"));
            assertThat(pb).isNotNull();
        } finally {
            OrgPositionTestBeans.MEMBERS.remove(w.a().id());
            OrgPositionTestBeans.HOLDERS.remove(pa);
        }
    }

    /**
     * CORE-P2-40: People re-runs its batch after fixes and reports again; the package goes from ACTIVATED_WITH_ERRORS to
     * ACTIVE once nothing fails any more. Repeated or stale reports change nothing.
     */
    @Test
    void aRerunMappingReportCompletesAPackageActivatedWithErrors() throws Exception {
        World w = world("reorg-rerun");
        UUID e1 = UUID.randomUUID();
        UUID e2 = UUID.randomUUID();
        OrgPositionTestBeans.MEMBERS.put(w.a().id(), List.of(new Member(e1, UUID.randomUUID(), "E1", "Nguyễn Văn A", null),
                new Member(e2, UUID.randomUUID(), "E2", "Trần Thị B", null)));
        try {
            UUID p = pkg(w.owner(), w, "RO-RERUN", TODAY);
            change(w.owner(), p, "{\"changeType\":\"MERGE\",\"orgUnitId\":\"" + w.a().id() + "\",\"targetOrgUnitId\":\""
                    + w.b().id() + "\"}").andExpect(status().isOk());
            mvc.perform(post("/api/v1/core/reorg-packages/" + p + "/mappings/auto").with(as(w.owner())))
                    .andExpect(status().isOk());
            submit(w.owner(), p, null).andExpect(status().isOk());
            assertThat(pkgStatus(p)).isEqualTo("ACTIVATING");
            UUID batch = UUID.randomUUID();

            // first run: E2 failed
            deliverMappingCompleted(w, p, 1, Map.of(e2, "position-full"), Ids.newId(), batch);
            assertThat(pkgStatus(p)).isEqualTo("ACTIVATED_WITH_ERRORS");
            assertThat(mappingStatus(p, e1)).isEqualTo("APPLIED");
            assertThat(mappingStatus(p, e2)).isEqualTo("FAILED");
            assertThat(audits(w.tenant(), "REORG_MAPPING_COMPLETE")).isOne();

            // the same run delivered again (another event id, e.g. People's direct reply): nothing changes
            deliverMappingCompleted(w, p, 1, Map.of(e2, "position-full"), Ids.newId(), batch);
            assertThat(audits(w.tenant(), "REORG_MAPPING_RERUN")).isZero();
            // a re-run that still fails E2, with another error: the error is refreshed, the package keeps its errors
            deliverMappingCompleted(w, p, 1, Map.of(e2, "unit-closed"), Ids.newId(), batch);
            assertThat(pkgStatus(p)).isEqualTo("ACTIVATED_WITH_ERRORS");
            assertThat(ADMIN.queryForObject("""
                    select error_message from core.reorg_mapping where reorg_package_id = ? and employment_id = ?""",
                    String.class, p, e2)).isEqualTo("unit-closed");

            // HR fixed E2 and re-ran the batch: no failure left
            UUID fixed = Ids.newId();
            deliverMappingCompleted(w, p, 2, Map.of(), fixed, batch);
            assertThat(pkgStatus(p)).isEqualTo("ACTIVE");
            assertThat(mappingStatus(p, e2)).isEqualTo("APPLIED");
            mvc.perform(get("/api/v1/core/reorg-packages/" + p).with(as(w.owner())))
                    .andExpect(jsonPath("$.status").value("ACTIVE"))
                    .andExpect(jsonPath("$.movedCount").value(2))
                    .andExpect(jsonPath("$.failedCount").value(0));
            assertThat(statusEvents(w.tenant(), p)).endsWith("ACTIVATED_WITH_ERRORS", "ACTIVE");
            assertThat(audits(w.tenant(), "REORG_MAPPING_RERUN")).isEqualTo(2);

            // a stale report (the first run, redelivered under a new id) and a duplicate event change nothing
            deliverMappingCompleted(w, p, 1, Map.of(e2, "position-full"), Ids.newId(), batch);
            deliverMappingCompleted(w, p, 2, Map.of(), fixed, batch);
            assertThat(pkgStatus(p)).isEqualTo("ACTIVE");
            assertThat(mappingStatus(p, e2)).isEqualTo("APPLIED");
            assertThat(audits(w.tenant(), "REORG_MAPPING_RERUN")).isEqualTo(2);
            assertThat(statusEvents(w.tenant(), p)).filteredOn("ACTIVE"::equals).hasSize(1);
        } finally {
            OrgPositionTestBeans.MEMBERS.remove(w.a().id());
        }
    }

    /**
     * BR-CORE-058: activating a package (core.ReorgActivated) re-resolves, once after commit, the open approvals filed
     * under the changed units whose definition asks for it; here the new manager of unit B takes the open step.
     */
    @Test
    void anActivatedPackageReResolvesOpenApprovalsUnderTheChangedUnits() throws Exception {
        World w = world("reorg-reresolve");
        TestProcessTypes.register(ADMIN);
        TestUser oldManager = FIX.user(w.tenant(), "old-mgr@test.local");
        TestUser newManager = FIX.user(w.tenant(), "new-mgr@test.local");
        TestUser employee = FIX.user(w.tenant(), "emp@test.local");
        ADMIN.update("update core.org_unit_version set manager_user_id = ? where org_unit_id = ?", oldManager.userId(),
                w.b().id());
        String draft = mvc.perform(post("/api/v1/core/workflow-definitions/drafts").with(as(w.owner()))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"processTypeCode":"att.TEST_OT","code":"OT-REORG","nameVi":"OT",
                                 "reresolveOnOrgChange":true,
                                 "steps":[{"stepKey":"lm","nameVi":"QL","resolver":{"type":"LINE_MANAGER"},
                                           "allowReturn":true}]}"""))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        mvc.perform(post("/api/v1/core/workflow-definitions/" + JsonPath.read(draft, "$.id") + "/versions/"
                        + JsonPath.read(draft, "$.versions[0].id") + "/publish").with(as(w.owner()))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"validFrom\":\"2020-01-01\"}"))
                .andExpect(status().isOk());
        UUID subject = UUID.randomUUID();
        StartResult started = TenantContext.callWith(new TenantContext(w.tenant(), employee.userId(),
                employee.identityId().toString(), "t", "vi-VN"), () -> workflow.start(new StartRequest(
                TestProcessTypes.OVERTIME, "att.overtime_request", subject, 1, "ot-" + subject, null, null, w.le(),
                w.b().id(), null, null, Map.of(), Map.of("otType", "WEEKDAY"), Map.of())));
        assertThat(pendingAssignees(started.instanceId())).containsExactly(oldManager.userId().toString());

        UUID p = pkg(w.owner(), w, "RO-RERESOLVE", TODAY);
        change(w.owner(), p, "{\"changeType\":\"CHANGE_MANAGER\",\"orgUnitId\":\"" + w.b().id()
                + "\",\"attributes\":{\"managerUserId\":\"" + newManager.userId() + "\"}}").andExpect(status().isOk());
        submit(w.owner(), p, null).andExpect(status().isOk());
        assertThat(pkgStatus(p)).isIn("ACTIVE", "ACTIVATED", "AWAITING_MAPPING");

        assertThat(pendingAssignees(started.instanceId())).containsExactly(newManager.userId().toString());
        assertThat(ADMIN.queryForList("""
                select comment from core.workflow_action_log where workflow_instance_id = ? and action = 'RERESOLVE'""",
                String.class, started.instanceId())).hasSize(1).first().asString().contains("RO-RERESOLVE");
    }

    /** Approver resolver POSITION_HOLDER (BR-CORE-022..024): the user accounts of the holders from People's SPI. */
    @Test
    void aPositionHolderStepGoesToTheHolderOfThePosition() throws Exception {
        World w = world("wf-position-holder");
        TestProcessTypes.register(ADMIN);
        UUID pa = position(w, "PH", w.a().id());
        TestUser holder = FIX.user(w.tenant(), "holder@test.local");
        TestUser employee = FIX.user(w.tenant(), "emp@test.local");
        UUID employment = UUID.randomUUID();
        ADMIN.update("update core.user_account set employment_id = ? where id = ?", employment, holder.userId());
        OrgPositionTestBeans.HOLDERS.put(pa, List.of(new Holder(employment, "E9", "Lê Văn C", BigDecimal.ONE,
                "PRIMARY", null)));
        try {
            mvc.perform(post("/api/v1/core/workflow-definitions/drafts").with(as(w.owner()))
                            .contentType(MediaType.APPLICATION_JSON).content("""
                                    {"processTypeCode":"att.TEST_OT","code":"OT-POS","nameVi":"OT",
                                     "steps":[{"stepKey":"pos","nameVi":"Người giữ vị trí",
                                               "resolver":{"type":"POSITION_HOLDER"},"allowReturn":true}]}"""))
                    .andExpect(status().isUnprocessableContent());
            String draft = mvc.perform(post("/api/v1/core/workflow-definitions/drafts").with(as(w.owner()))
                            .contentType(MediaType.APPLICATION_JSON).content("""
                                    {"processTypeCode":"att.TEST_OT","code":"OT-POS","nameVi":"OT",
                                     "steps":[{"stepKey":"pos","nameVi":"Người giữ vị trí",
                                               "resolver":{"type":"POSITION_HOLDER","params":{"positionId":"%s"}},
                                               "allowReturn":true}]}""".formatted(pa)))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            mvc.perform(post("/api/v1/core/workflow-definitions/" + JsonPath.read(draft, "$.id") + "/versions/"
                            + JsonPath.read(draft, "$.versions[0].id") + "/publish").with(as(w.owner()))
                            .contentType(MediaType.APPLICATION_JSON).content("{\"validFrom\":\"2020-01-01\"}"))
                    .andExpect(status().isOk());
            UUID subject = UUID.randomUUID();
            StartResult started = TenantContext.callWith(new TenantContext(w.tenant(), employee.userId(),
                    employee.identityId().toString(), "t", "vi-VN"), () -> workflow.start(new StartRequest(
                    TestProcessTypes.OVERTIME, "att.overtime_request", subject, 1, "ot-" + subject, null, null, w.le(),
                    w.a().id(), null, null, Map.of(), Map.of("otType", "WEEKDAY"), Map.of())));
            assertThat(pendingAssignees(started.instanceId())).containsExactly(holder.userId().toString());
        } finally {
            OrgPositionTestBeans.HOLDERS.remove(pa);
        }
    }

    private static List<String> pendingAssignees(UUID instanceId) {
        return ADMIN.queryForList("""
                select assignee_user_id::text from core.workflow_task
                 where workflow_instance_id = ? and status = 'PENDING' order by assignee_user_id""",
                String.class, instanceId);
    }

    @Test
    void aTenantOwnersRetroPackageNeedsAReasonAndIsSelfApproved() throws Exception {
        World w = world("reorg-retro");
        TestUser planner = planner(w);

        UUID p = pkg(planner, w, "RO-RETRO", TODAY.minusDays(10));
        change(planner, p, "{\"changeType\":\"RENAME\",\"orgUnitId\":\"" + w.b().id()
                + "\",\"attributes\":{\"nameVi\":\"Phòng B mới\"}}").andExpect(status().isOk());
        submit(planner, p, "Quyết định ký trễ").andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("reorg-backdate-forbidden"));
        submit(w.owner(), p, null).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("retro-reason-required"));

        // CORE-P2-01/02: the Tenant Owner's own package is self-approved in the workflow engine and, being due,
        // activated right after the submit
        String body = submit(w.owner(), p, "Quyết định ký trễ").andExpect(status().isOk())
                .andExpect(jsonPath("$.retro").value(true))
                .andReturn().getResponse().getContentAsString();
        UUID instance = UUID.fromString(JsonPath.read(body, "$.workflowInstanceId"));
        assertThat(pkgStatus(p)).isEqualTo("ACTIVE");
        assertThat(ADMIN.queryForObject("""
                select status from core.workflow_instance where tenant_id = ? and id = ? and subject_id = ?""",
                String.class, w.tenant(), instance, p)).isEqualTo("APPROVED");
        assertThat(ADMIN.queryForObject("""
                select count(*) from core.workflow_action_log where tenant_id = ? and workflow_instance_id = ?
                   and action = 'SELF_APPROVE' and actor_user_id = ?""", Integer.class,
                w.tenant(), instance, w.owner().userId())).isOne();
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where tenant_id = ? and action = 'WORKFLOW_SELF_APPROVE'
                   and object_id = ?""", Integer.class, w.tenant(), instance)).isOne();
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where tenant_id = ? and action = 'REORG_SELF_APPROVE'""",
                Integer.class, w.tenant())).isZero();
        assertThat(ADMIN.queryForObject("""
                select name_vi from core.org_unit_version where org_unit_id = ? and valid_from = ?""",
                String.class, w.b().id(), Date.valueOf(TODAY.minusDays(10)))).isEqualTo("Phòng B mới");
    }

    /** CORE-P2-04 (D-core-02): a package crossing a locked payroll period is refused; retro periods are published. */
    @Test
    void aRetroPackageCrossingALockedPayrollPeriodIsRefusedAndTheAffectedPeriodsArePublished() throws Exception {
        World w = world("reorg-lock");
        UUID group = Ids.newId();
        ADMIN.update("""
                insert into pay.pay_group (tenant_id, id, code, name, legal_entity_id, pay_day, std_day_value)
                values (?, ?, 'VP', 'Văn phòng', ?, 5, 26)""", w.tenant(), group, w.le());
        LocalDate lockedEnd = TODAY.minusDays(6);
        UUID period = RunFixtures.period(ADMIN, w.tenant(), group, lockedEnd.withDayOfMonth(1), lockedEnd);
        RunFixtures.run(ADMIN, w.tenant(), group, period, w.le(), "APPROVED");
        TestUser payroll = FIX.user(w.tenant(), "payroll-" + w.tenant().toString().substring(24) + "@test.local");
        FIX.assign(payroll, FIX.role(w.tenant(), "PAYROLL_OFFICER", false, "pay.run.view", "pay.run.update"),
                "LEGAL_ENTITY", List.of(w.le()), false, START, null);

        UUID locked = pkg(w.owner(), w, "RO-LOCKED", lockedEnd.minusDays(2));
        change(w.owner(), locked, "{\"changeType\":\"RENAME\",\"orgUnitId\":\"" + w.b().id()
                + "\",\"attributes\":{\"nameVi\":\"Phòng B khóa\"}}").andExpect(status().isOk());
        mvc.perform(post("/api/v1/core/reorg-packages/" + locked + "/impact").with(as(w.owner())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.issues[?(@.code == 'reorg-period-locked')].severity").value(hasItem("BLOCKING")));
        submit(w.owner(), locked, "Quyết định ký trễ").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("reorg-period-locked"))
                .andExpect(jsonPath("$.lockedThrough").value(lockedEnd.toString()));
        assertThat(pkgStatus(locked)).isEqualTo("DRAFT");

        // after the locked period: accepted (backdate right + reason), activated, and the periods are published
        LocalDate eff = lockedEnd.plusDays(1);
        UUID retro = pkg(w.owner(), w, "RO-OPEN", eff);
        change(w.owner(), retro, "{\"changeType\":\"RENAME\",\"orgUnitId\":\"" + w.b().id()
                + "\",\"attributes\":{\"nameVi\":\"Phòng B mới\"}}").andExpect(status().isOk());
        submit(w.owner(), retro, "Quyết định ký trễ").andExpect(status().isOk());
        assertThat(pkgStatus(retro)).isEqualTo("ACTIVE");
        Map<String, Object> event = ADMIN.queryForMap("""
                select payload->>'affectedFrom' as from_day, payload->>'affectedThrough' as through_day,
                       payload->'legalEntityIds'->>0 as le
                  from core.outbox_event where tenant_id = ? and event_type = 'core.ReorgRetroActivated'
                   and aggregate_id = ?""", w.tenant(), retro);
        assertThat(event.get("from_day")).isEqualTo(eff.toString());
        assertThat(event.get("through_day")).isEqualTo(TODAY.minusDays(1).toString());
        assertThat(event.get("le")).isEqualTo(w.le().toString());
        assertThat(ADMIN.queryForObject("""
                select count(*) from core.notification where tenant_id = ? and recipient_user_id = ?
                   and event_code = 'core.ReorgRetroActivated' and source_ref_id = ?""", Integer.class,
                w.tenant(), payroll.userId(), retro)).isOne();
    }

    @Test
    void aPlannersPackageWaitsForTheTenantOwnerAndCanBeCancelled() throws Exception {
        World w = world("reorg-pending");
        TestUser planner = planner(w);
        UUID p = pkg(planner, w, "RO-LATER", TODAY.plusMonths(1));
        change(planner, p, "{\"changeType\":\"RENAME\",\"orgUnitId\":\"" + w.b().id()
                + "\",\"attributes\":{\"nameVi\":\"Phòng B mới\"}}").andExpect(status().isOk());
        submit(planner, p, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING_APPROVAL"));
        assertThat(pendingTask(w.owner())).isNotNull();

        // cancelling a pending package also cancels its approval
        mvc.perform(post("/api/v1/core/reorg-packages/" + p + "/cancel").with(as(w.owner()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"Đổi phương án\",\"version\":" + version(p) + "}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED"));
        assertThat(ADMIN.queryForObject("""
                select i.status from core.workflow_instance i join core.reorg_package p on p.workflow_instance_id = i.id
                 where p.id = ?""", String.class, p)).isEqualTo("CANCELLED");
    }

    @Test
    void packageModeBlocksDirectOrgEdits() throws Exception {
        World w = world("reorg-mode");
        mvc.perform(put("/api/v1/core/settings/core.org_change_mode").with(as(w.owner()))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"level\":\"TENANT\",\"value\":\"PACKAGE\"}"))
                .andExpect(status().isOk());
        int v = ADMIN.queryForObject("select version from core.org_unit where id = ?", Integer.class, w.b().id());
        mvc.perform(post("/api/v1/core/org-units/" + w.b().id() + "/close").with(as(w.owner()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"effectiveFrom\":\"" + TODAY.plusDays(1) + "\",\"version\":" + v + "}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("reorg-package-required"));
    }

    private void deliverMappingCompleted(World w, UUID pkg, int moved) throws Exception {
        deliverMappingCompleted(w, pkg, moved, Map.of(), Ids.newId(), null);
    }

    /** People's {@code people.ReorgMappingCompleted}: {@code failures} employment id -> error code (the whole list). */
    private void deliverMappingCompleted(World w, UUID pkg, int moved, Map<UUID, String> failures, UUID eventId,
            UUID batchId) throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("packageId", pkg);
        payload.put("batchId", batchId);
        payload.put("moved", moved);
        payload.put("failed", failures.size());
        payload.put("failures", failures.entrySet().stream()
                .map(f -> Map.of("employmentId", f.getKey(), "errorCode", f.getValue()))
                .toList());
        BusEvent e = new BusEvent(eventId, "people.ReorgMappingCompleted", 1, "hr", w.tenant(), w.le(),
                "reorg_package", pkg, Instant.now(), TODAY, null, false, false, json.writeValueAsString(payload));
        BusConsumer consumer = consumers.stream().filter(c -> c.name().equals("core.ReorgMapping")).findFirst()
                .orElseThrow();
        TenantContext.callWith(new TenantContext(w.tenant(), null, "bus", "t", null), () -> {
            consumer.handle(e);
            return null;
        });
    }

    static String mappingStatus(UUID pkg, UUID employment) {
        return ADMIN.queryForObject("""
                select status from core.reorg_mapping where reorg_package_id = ? and employment_id = ?""",
                String.class, pkg, employment);
    }

    static int audits(UUID tenant, String action) {
        return ADMIN.queryForObject("select count(*) from audit.audit_event where tenant_id = ? and action = ?",
                Integer.class, tenant, action);
    }

    static List<String> statusEvents(UUID tenant, UUID pkg) {
        return ADMIN.queryForList("""
                select payload ->> 'status' from core.outbox_event
                 where tenant_id = ? and event_type = 'core.ReorgPackageStatusChanged' and aggregate_id = ?
                 order by occurred_at, id""", String.class, tenant, pkg);
    }
}
