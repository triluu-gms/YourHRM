package vn.yourhrm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.core.api.CompanyGroupProvisioning;
import vn.yourhrm.core.api.CoreEvents.OrgUnitChanged;
import vn.yourhrm.core.internal.application.CoreUserLifecycleJob;
import vn.yourhrm.shared.common.bus.BusConsumer;
import vn.yourhrm.shared.common.bus.BusEvent;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.workflow.api.WorkflowService;
import vn.yourhrm.shared.workflow.api.WorkflowService.StartRequest;
import vn.yourhrm.shared.workflow.api.WorkflowService.StartResult;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.RecordedEvents;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;
import vn.yourhrm.support.TestProcessTypes;

/**
 * User provisioning from People events (BR-CORE-030, P-04): {@code people.EmployeeHired} (preview / final, rehire,
 * concurrent hire), {@code people.HireCancelled}, {@code people.TerminationScheduled} with the planned revocation,
 * hand-over of open approval tasks, FORMER_EMPLOYEE and its window, {@code people.TerminationCancelled}, the inbox
 * dedupe, the preview screen, and the daily Core job (expired users, due revocations, org units taking effect).
 */
class UserLifecycleIT extends IntegrationTest {

    private static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final LocalDate TODAY = LocalDate.now(VN);

    @Autowired
    List<BusConsumer> consumers;

    @Autowired
    JsonMapper json;

    @Autowired
    CoreUserLifecycleJob job;

    @Autowired
    WorkflowService workflow;

    @Autowired
    CompanyGroupProvisioning provisioning;

    @BeforeAll
    static void processTypes() {
        TestProcessTypes.register(ADMIN);
    }

    record World(UUID tenant, UUID le, TestFixtures.OrgUnit root, TestFixtures.OrgUnit sales, TestUser owner,
            TestUser director) {
    }

    private World world(String slug, boolean autoCreate) throws Exception {
        UUID tenant = FIX.tenant(slug);
        TenantContext.callWith(new TenantContext(tenant, null, null, "t", null), provisioning::provision);
        TestUser owner = FIX.user(tenant, "owner@test.local");
        FIX.assign(owner, ADMIN.queryForObject("select id from core.role where tenant_id = ? and code = 'TENANT_OWNER'",
                UUID.class, tenant), "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        UUID le = FIX.legalEntity(tenant, "LE");
        TestUser director = FIX.user(tenant, "director@test.local");
        TestFixtures.OrgUnit root = FIX.orgUnit(tenant, "R", null, le, null, TestFixtures.EPOCH, null);
        TestFixtures.OrgUnit sales = FIX.orgUnit(tenant, "SALES", root, le, null, TestFixtures.EPOCH, null);
        ADMIN.update("update core.org_unit_version set manager_user_id = ? where org_unit_id = ?", director.userId(),
                root.id());
        if (autoCreate) {
            ADMIN.update("insert into core.setting_value (tenant_id, setting_key, value) "
                    + "values (?, 'core.auto_create_user', 'true')", tenant);
        }
        return new World(tenant, le, root, sales, owner, director);
    }

    // ------------------------------------------------------------------------------------------------ helpers

    private BusConsumer lifecycle() {
        return consumers.stream().filter(c -> c.name().equals("core.UserLifecycle")).findFirst().orElseThrow();
    }

    /** Delivers a People event to Core's consumer the way the bus does (event's tenant context); returns its id. */
    private UUID deliver(UUID tenant, String type, Map<String, Object> payload) throws Exception {
        UUID id = Ids.newId();
        deliver(tenant, id, type, payload);
        return id;
    }

    private void deliver(UUID tenant, UUID id, String type, Map<String, Object> payload) throws Exception {
        BusEvent e = new BusEvent(id, type, 1, "hr", tenant, (UUID) payload.get("legalEntityId"), "employment",
                (UUID) payload.get("employmentId"), Instant.now(), TODAY, null, false, false,
                json.writeValueAsString(payload));
        TenantContext.callWith(new TenantContext(tenant, null, "bus", "t", null), () -> {
            lifecycle().handle(e);
            return null;
        });
    }

    private static Map<String, Object> hired(World w, UUID person, UUID employment, boolean preview, String hireType,
            String employeeNo, LocalDate hireDate, UUID previousEmployment) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("tenantId", w.tenant());
        p.put("legalEntityId", w.le());
        p.put("personId", person);
        p.put("employmentId", employment);
        p.put("effectiveDate", hireDate.toString());
        p.put("preview", preview);
        p.put("hireType", hireType);
        p.put("employeeNo", employeeNo);
        p.put("fullName", "Lê Bình " + employeeNo);
        p.put("hireDate", hireDate.toString());
        p.put("previousEmploymentId", previousEmployment);
        return p;
    }

    private static Map<String, Object> employmentOnly(World w, UUID employment) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("tenantId", w.tenant());
        p.put("legalEntityId", w.le());
        p.put("employmentId", employment);
        p.put("effectiveDate", TODAY.toString());
        return p;
    }

    private static Map<String, Object> terminationScheduled(World w, UUID employment, LocalDate lastWorkingDay,
            Instant revocationAt) {
        Map<String, Object> p = employmentOnly(w, employment);
        p.put("lastWorkingDate", lastWorkingDay.toString());
        p.put("terminationDate", lastWorkingDay.plusDays(1).toString());
        p.put("accessRevocationDate", lastWorkingDay.toString());
        p.put("accessRevocationAt", revocationAt == null ? null : revocationAt.toString());
        return p;
    }

    private static Map<String, Object> user(UUID tenant, UUID employment) {
        return ADMIN.queryForMap("""
                select u.id, u.login, u.status, u.employment_id, u.person_id, ue.status as link_status,
                       ue.access_revocation_at
                  from core.user_employment ue join core.user_account u on u.id = ue.user_account_id
                 where ue.tenant_id = ? and ue.employment_id = ?""", tenant, employment);
    }

    private static String userStatus(UUID userId) {
        return ADMIN.queryForObject("select status from core.user_account where id = ?", String.class, userId);
    }

    private static List<String> outboxStatuses(UUID tenant, UUID userId) {
        return ADMIN.queryForList("""
                select payload ->> 'status' from core.outbox_event
                 where tenant_id = ? and event_type = 'core.UserStatusChanged' and aggregate_id = ?
                 order by occurred_at, id""", String.class, tenant, userId);
    }

    private static <T> T in(UUID tenant, Callable<T> call) throws Exception {
        return TenantContext.callWith(new TenantContext(tenant, null, "core-user-lifecycle-job", "t", null), call);
    }

    // ------------------------------------------------------------------------------------------------ hire

    @Test
    void aPreviewHireInvitesTheUserAndTheFinalHireActivatesIt() throws Exception {
        World w = world("ulc-hire", true);
        UUID person = Ids.newId();
        UUID employment = Ids.newId();
        LocalDate hireDate = TODAY.plusDays(7);

        UUID previewEvent = deliver(w.tenant(), "people.EmployeeHired",
                hired(w, person, employment, true, "NEW", "NV00042", hireDate, null));
        Map<String, Object> u = user(w.tenant(), employment);
        UUID userId = (UUID) u.get("id");
        // no work e-mail on file: the employee number is the login
        assertThat(u).containsEntry("login", "NV00042").containsEntry("status", "INVITED")
                .containsEntry("link_status", "PREVIEW").containsEntry("employment_id", employment)
                .containsEntry("person_id", person);
        assertThat(outboxStatuses(w.tenant(), userId)).containsExactly("INVITED");
        assertThat(ADMIN.queryForObject("""
                select status from core.inbox_message where tenant_id = ? and consumer = 'core.UserLifecycle'
                   and event_id = ?""", String.class, w.tenant(), previewEvent)).isEqualTo("PROCESSED");

        // the same event delivered again (bus retry) is a duplicate
        deliver(w.tenant(), previewEvent, "people.EmployeeHired",
                hired(w, person, employment, true, "NEW", "NV00042", hireDate, null));
        assertThat(ADMIN.queryForObject("select count(*) from core.user_account where tenant_id = ? and login = 'NV00042'",
                Integer.class, w.tenant())).isOne();

        // the preview screen (tenant-wide core.user.view)
        mvc.perform(get("/api/v1/core/user-provisioning").param("kind", "UPCOMING").with(as(w.owner())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].login").value("NV00042"))
                .andExpect(jsonPath("$[0].linkStatus").value("PREVIEW"))
                .andExpect(jsonPath("$[0].hireDate").value(hireDate.toString()));
        mvc.perform(get("/api/v1/core/user-provisioning").param("kind", "BOGUS").with(as(w.owner())))
                .andExpect(status().isUnprocessableEntity());
        mvc.perform(get("/api/v1/core/user-provisioning").with(as(w.director())))
                .andExpect(status().isForbidden());

        deliver(w.tenant(), "people.EmployeeHired",
                hired(w, person, employment, false, "NEW", "NV00042", hireDate, null));
        assertThat(user(w.tenant(), employment)).containsEntry("status", "ACTIVE").containsEntry("link_status", "ACTIVE")
                .containsEntry("id", userId);
        assertThat(outboxStatuses(w.tenant(), userId)).containsExactly("INVITED", "ACTIVE");
        mvc.perform(get("/api/v1/core/user-provisioning").param("kind", "RECENT").with(as(w.owner())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].login", hasItem("NV00042")));
    }

    @Test
    void noUserIsCreatedWhenAutoCreateIsOffAndACancelledHireDeactivatesTheInvitation() throws Exception {
        World off = world("ulc-off", false);
        UUID employment = Ids.newId();
        deliver(off.tenant(), "people.EmployeeHired",
                hired(off, Ids.newId(), employment, false, "NEW", "NV1", TODAY, null));
        assertThat(ADMIN.queryForObject("select count(*) from core.user_employment where tenant_id = ?", Integer.class,
                off.tenant())).isZero();
        assertThat(ADMIN.queryForObject("select status from core.inbox_message where tenant_id = ? "
                + "and consumer = 'core.UserLifecycle'", String.class, off.tenant())).isEqualTo("SKIPPED");

        World w = world("ulc-cancel", true);
        UUID cancelled = Ids.newId();
        deliver(w.tenant(), "people.EmployeeHired",
                hired(w, Ids.newId(), cancelled, true, "NEW", "NV2", TODAY.plusDays(5), null));
        UUID userId = (UUID) user(w.tenant(), cancelled).get("id");
        deliver(w.tenant(), "people.HireCancelled", employmentOnly(w, cancelled));
        assertThat(user(w.tenant(), cancelled)).containsEntry("link_status", "CANCELLED")
                .containsEntry("status", "DEACTIVATED");
        assertThat(outboxStatuses(w.tenant(), userId)).containsExactly("INVITED", "DEACTIVATED");
    }

    @Test
    void aRehireReactivatesTheSameUserAndAConcurrentHireKeepsTheCurrentEmployment() throws Exception {
        World w = world("ulc-rehire", true);
        UUID person = Ids.newId();
        UUID first = Ids.newId();
        deliver(w.tenant(), "people.EmployeeHired", hired(w, person, first, false, "NEW", "NV10", TODAY.minusYears(2), null));
        UUID userId = (UUID) user(w.tenant(), first).get("id");

        // concurrent hire in a second employment of the same person: same user, scope stays on the first employment
        UUID concurrent = Ids.newId();
        deliver(w.tenant(), "people.EmployeeHired",
                hired(w, person, concurrent, false, "CONCURRENT", "NV11", TODAY.minusYears(1), null));
        assertThat(user(w.tenant(), concurrent)).containsEntry("id", userId).containsEntry("employment_id", first);

        // leaving one of two employments keeps the user active and moves the scope to the remaining one
        deliver(w.tenant(), "people.TerminationScheduled",
                terminationScheduled(w, first, TODAY.minusDays(1), null));
        assertThat(user(w.tenant(), first)).containsEntry("link_status", "ENDED").containsEntry("status", "ACTIVE")
                .containsEntry("employment_id", concurrent);
        deliver(w.tenant(), "people.TerminationScheduled",
                terminationScheduled(w, concurrent, TODAY.minusDays(1), null));
        assertThat(userStatus(userId)).isEqualTo("FORMER_EMPLOYEE");

        // rehire: same person, new employment → the same user is re-activated and follows the new employment
        UUID rehire = Ids.newId();
        deliver(w.tenant(), "people.EmployeeHired", hired(w, person, rehire, false, "REHIRE", "NV10", TODAY, first));
        assertThat(user(w.tenant(), rehire)).containsEntry("id", userId).containsEntry("status", "ACTIVE")
                .containsEntry("employment_id", rehire);
        assertThat(ADMIN.queryForObject("select count(*) from core.user_account where tenant_id = ? and person_id = ?",
                Integer.class, w.tenant(), person)).isOne();
        assertThat(outboxStatuses(w.tenant(), userId)).containsExactly("ACTIVE", "FORMER_EMPLOYEE", "ACTIVE");
    }

    // ------------------------------------------------------------------------------------------------ separation

    @Test
    void aPlannedRevocationHandsOverOpenTasksAndMakesTheLeaverAFormerEmployee() throws Exception {
        World w = world("ulc-leave", true);
        UUID employment = Ids.newId();
        deliver(w.tenant(), "people.EmployeeHired",
                hired(w, Ids.newId(), employment, false, "NEW", "NV20", TODAY.minusYears(1), null));
        UUID leaver = (UUID) user(w.tenant(), employment).get("id");
        // the leaver manages SALES and has a pending approval task
        ADMIN.update("update core.org_unit_version set manager_user_id = ? where org_unit_id = ?", leaver,
                w.sales().id());
        TestUser requester = FIX.user(w.tenant(), "employee@test.local");
        UUID subject = UUID.randomUUID();
        StartResult started = TenantContext.callWith(new TenantContext(w.tenant(), requester.userId(),
                requester.identityId().toString(), "t", "vi-VN"), () -> workflow.start(new StartRequest(
                TestProcessTypes.LEAVE, "att.leave_request", subject, 3, "key-" + subject, null, null, w.le(),
                w.sales().id(), null, null, Map.of("days", 2), Map.of("leaveType", "ANNUAL"), Map.of())));
        UUID task = ADMIN.queryForObject("""
                select id from core.workflow_task where workflow_instance_id = ? and status = 'PENDING'""", UUID.class,
                started.instanceId());
        assertThat(ADMIN.queryForObject("select assignee_user_id from core.workflow_task where id = ?", UUID.class,
                task)).isEqualTo(leaver);

        // planned for the last working day (future): nothing happens yet; the plan shows on the screen
        LocalDate lastDay = TODAY.plusDays(3);
        deliver(w.tenant(), "people.TerminationScheduled", terminationScheduled(w, employment, lastDay, null));
        Map<String, Object> planned = user(w.tenant(), employment);
        assertThat(planned).containsEntry("status", "ACTIVE").containsEntry("link_status", "ACTIVE");
        assertThat(((java.sql.Timestamp) planned.get("access_revocation_at")).toInstant())
                .isEqualTo(lastDay.atTime(23, 59).atZone(VN).toInstant());
        mvc.perform(get("/api/v1/core/user-provisioning").param("kind", "REVOCATIONS").with(as(w.owner())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].login").value("NV20"));
        assertThat(in(w.tenant(), () -> job.runDaily(TODAY))).containsEntry("ACCESS_REVOCATIONS", 0);

        // the moment has come (simulated): the daily job revokes
        ADMIN.update("update core.user_employment set access_revocation_at = now() - interval '1 minute' "
                + "where employment_id = ?", employment);
        assertThat(in(w.tenant(), () -> job.runDaily(TODAY))).containsEntry("ACCESS_REVOCATIONS", 1);
        assertThat(user(w.tenant(), employment)).containsEntry("status", "FORMER_EMPLOYEE")
                .containsEntry("link_status", "ENDED");
        assertThat(ADMIN.queryForObject("select access_revoked_at is not null from core.user_account where id = ?",
                Boolean.class, leaver)).isTrue();
        // the task went up the tree to the director, with the trail
        assertThat(ADMIN.queryForMap("select assignee_user_id, assigned_via, status from core.workflow_task where id = ?",
                task)).containsEntry("assignee_user_id", w.director().userId()).containsEntry("assigned_via", "FALLBACK")
                .containsEntry("status", "PENDING");
        assertThat(ADMIN.queryForObject("""
                select count(*) from core.workflow_action_log where workflow_instance_id = ? and action = 'REASSIGN'""",
                Integer.class, started.instanceId())).isOne();
        assertThat(outboxStatuses(w.tenant(), leaver)).containsExactly("ACTIVE", "FORMER_EMPLOYEE");
        // idempotent
        assertThat(in(w.tenant(), () -> job.runDaily(TODAY))).containsEntry("ACCESS_REVOCATIONS", 0);

        // the separation is cancelled: access comes back
        deliver(w.tenant(), "people.TerminationCancelled", employmentOnly(w, employment));
        assertThat(user(w.tenant(), employment)).containsEntry("status", "ACTIVE").containsEntry("link_status", "ACTIVE")
                .containsEntry("access_revocation_at", null);

        // revoked again (already due) and then past the FORMER_EMPLOYEE window → DEACTIVATED
        deliver(w.tenant(), "people.TerminationScheduled",
                terminationScheduled(w, employment, TODAY.minusDays(2), Instant.now().minus(1, ChronoUnit.HOURS)));
        assertThat(userStatus(leaver)).isEqualTo("FORMER_EMPLOYEE");
        ADMIN.update("insert into core.setting_value (tenant_id, setting_key, value) "
                + "values (?, 'core.former_employee_access_days', '30')", w.tenant());
        assertThat(in(w.tenant(), () -> job.runDaily(TODAY))).containsEntry("FORMER_EMPLOYEES", 0);
        ADMIN.update("update core.user_account set access_revoked_at = now() - interval '31 days' where id = ?", leaver);
        assertThat(in(w.tenant(), () -> job.runDaily(TODAY))).containsEntry("FORMER_EMPLOYEES", 1);
        assertThat(userStatus(leaver)).isEqualTo("DEACTIVATED");
    }

    @Test
    void employeeTerminatedIsTheSafetyNetWhenNoPlanWasApplied() throws Exception {
        World w = world("ulc-net", true);
        UUID employment = Ids.newId();
        deliver(w.tenant(), "people.EmployeeHired",
                hired(w, Ids.newId(), employment, false, "NEW", "NV30", TODAY.minusYears(1), null));
        Map<String, Object> p = employmentOnly(w, employment);
        p.put("terminationDate", TODAY.minusDays(1).toString());
        p.put("accessRevocationDate", TODAY.minusDays(2).toString());
        deliver(w.tenant(), "people.EmployeeTerminated", p);
        assertThat(user(w.tenant(), employment)).containsEntry("status", "FORMER_EMPLOYEE")
                .containsEntry("link_status", "ENDED");
    }

    // ------------------------------------------------------------------------------------------------ daily job

    @Test
    void theDailyJobRunsForEveryTenantAndAnnouncesOrgUnitsTakingEffect() throws Exception {
        World w = world("ulc-daily", false);
        TestUser auditor = FIX.user(w.tenant(), "auditor@ext.vn");
        ADMIN.update("update core.user_account set expires_at = now() - interval '1 day' where id = ?",
                auditor.userId());
        job.runAllTenants(TODAY);
        assertThat(userStatus(auditor.userId())).isEqualTo("DEACTIVATED");

        LocalDate effective = TODAY.plusDays(5);
        TestFixtures.OrgUnit future = FIX.orgUnit(w.tenant(), "NEW", w.root(), w.le(), null, effective, null);
        assertThat(in(w.tenant(), () -> job.runDaily(effective.minusDays(1)))).containsEntry("ORG_UNITS_EFFECTIVE", 0);
        assertThat(in(w.tenant(), () -> job.runDaily(effective))).containsEntry("ORG_UNITS_EFFECTIVE", 1);
        assertThat(RecordedEvents.of(OrgUnitChanged.class))
                .filteredOn(e -> e.orgUnitId().equals(future.id()) && "EFFECTIVE".equals(e.change()))
                .singleElement().extracting(OrgUnitChanged::effectiveFrom).isEqualTo(effective);
    }
}
