package vn.yourhrm.saas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.saas.internal.application.reporting.ReportExportService;
import vn.yourhrm.saas.internal.application.reporting.ReportScheduleService;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.PeopleFixtures;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.OrgUnit;
import vn.yourhrm.support.TestFixtures.TestUser;
import vn.yourhrm.support.TestObjectStorage;

/**
 * BR-SAAS-053 background exports and BR-SAAS-048 scheduled reports through the REST API: everything is checked when
 * queued, the worker runs the export AS THE REQUESTER (scope and masking of the requester at run time; a requester who
 * lost the right gets a FAILED export, no data), the file is the requester's only (others get 404), downloads and the
 * export itself are audited, files expire; a schedule queues its export as its owner and moves to its next slot.
 */
class ReportExportIT extends IntegrationTest {

    static final PeopleFixtures PPL = new PeopleFixtures(ADMIN, FIX);

    @Autowired
    ReportExportService exports;

    @Autowired
    ReportScheduleService schedules;

    @Autowired
    tools.jackson.databind.json.JsonMapper json;

    @Autowired
    vn.yourhrm.core.internal.application.AuthorisationCache authCache;

    @Autowired
    vn.yourhrm.shared.common.storage.ObjectStorage storage;

    @Autowired
    vn.yourhrm.core.internal.application.NotificationTemplateRegistry templates;

    record World(UUID tenant, UUID le, TestUser admin, TestUser scoped, TestUser noExport) {
    }

    World world(String slug) {
        UUID tenant = FIX.tenant(slug);
        UUID le = FIX.legalEntity(tenant, "LE1");
        UUID le2 = FIX.legalEntity(tenant, "LE2");
        OrgUnit u1 = FIX.orgUnit(tenant, "U1", null, le, null, TestFixtures.EPOCH, null);
        OrgUnit u2 = FIX.orgUnit(tenant, "U2", null, le2, null, TestFixtures.EPOCH, null);
        PPL.employee(tenant, le, u1, "Nguyễn Thị", "Ánh", LocalDate.of(2025, 1, 6));
        PPL.employee(tenant, le2, u2, "Trần Văn", "Đức", LocalDate.of(2025, 1, 6));
        List<String> all = new ArrayList<>(FIX.allCorePermissions());
        all.addAll(PPL.allHrPermissions());
        all.add(SaasPermissions.REPORT_VIEW);
        all.add(SaasPermissions.REPORT_EXPORT);
        all.add(SaasPermissions.REPORT_SCHEDULE_UPDATE);
        UUID adminRole = FIX.role(tenant, "REPORT_ALL", false, all.toArray(String[]::new));
        TestUser admin = FIX.user(tenant, "rx-admin-" + tenant.toString().substring(24) + "@test.local");
        FIX.assign(admin, adminRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        TestUser scoped = PPL.userWith(tenant, "LEGAL_ENTITY", List.of(le), PeoplePermissions.EMPLOYEE_VIEW,
                PeoplePermissions.EMPLOYEE_EXPORT, SaasPermissions.REPORT_VIEW, SaasPermissions.REPORT_EXPORT,
                SaasPermissions.REPORT_SCHEDULE_UPDATE);
        ADMIN.update("""
                update core.role_permission set field_mask_level = 'PII' where tenant_id = ? and role_id in
                  (select role_id from core.role_assignment where tenant_id = ? and user_id = ?)""", tenant, tenant,
                scoped.userId());
        TestUser noExport = PPL.userWith(tenant, "TENANT", List.of(), PeoplePermissions.EMPLOYEE_VIEW,
                SaasPermissions.REPORT_VIEW, SaasPermissions.REPORT_EXPORT);
        return new World(tenant, le, admin, scoped, noExport);
    }

    ResultActions postJson(TestUser u, String path, String json) throws Exception {
        return mvc.perform(post(path).with(as(u)).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    String id(ResultActions r) throws Exception {
        return json.readTree(r.andReturn().getResponse().getContentAsString()).path("id").asString();
    }

    String objectKey(UUID tenant, String exportId) {
        return ADMIN.queryForObject("select object_key from saas.report_export where tenant_id = ? and id = ?::uuid",
                String.class, tenant, exportId);
    }

    @Test
    void aBackgroundExportRunsAsTheRequesterAndOnlyTheRequesterDownloadsIt() throws Exception {
        World w = world("rx-run");
        String all = id(postJson(w.admin(), "/api/v1/saas/report-exports/reports/hr.employee_roster",
                "{\"format\":\"csv\"}").andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("QUEUED")).andExpect(jsonPath("$.format").value("CSV")));
        String mine = id(postJson(w.scoped(), "/api/v1/saas/report-exports/lists/hr.employees",
                "{\"format\":\"csv\",\"columns\":[\"fullName\",\"birthDate\"]}").andExpect(status().isAccepted()));
        // checked when queued: unknown parameter, list without its export permission
        postJson(w.admin(), "/api/v1/saas/report-exports/reports/hr.employee_roster",
                "{\"parameters\":{\"colour\":\"red\"}}").andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("unknown-parameter"));
        postJson(w.noExport(), "/api/v1/saas/report-exports/lists/hr.employees", "{}")
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("export-not-permitted"));

        assertThat(exports.drain()).isGreaterThanOrEqualTo(2); // the worker serves every tenant

        mvc.perform(get("/api/v1/saas/report-exports").with(as(w.admin()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].status").value("READY")).andExpect(jsonPath("$[0].rowCount").value(2))
                .andExpect(jsonPath("$[0].expiresAt").isNotEmpty());
        // the scoped requester: their LE only, personal data masked (their rights when it ran)
        mvc.perform(get("/api/v1/saas/report-exports").with(as(w.scoped()))).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].rowCount").value(1));
        String csv = new String(storage.get(w.tenant(), objectKey(w.tenant(), mine)),
                StandardCharsets.UTF_8);
        assertThat(csv.split("\r\n")).containsExactly("﻿Họ và tên,Ngày sinh", "Nguyễn Thị Ánh,••••");

        // someone else's export is not found; one's own gives a short signed link, counted
        mvc.perform(get("/api/v1/saas/report-exports/" + all + "/download").with(as(w.scoped())))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/saas/report-exports/" + all + "/download").with(as(w.admin())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.url").isNotEmpty())
                .andExpect(jsonPath("$.fileName").value(org.hamcrest.Matchers.endsWith(".csv")));
        assertThat(ADMIN.queryForObject("select download_count from saas.report_export where id = ?::uuid",
                Integer.class, all)).isEqualTo(1);

        // the export (mode BACKGROUND, as the requester) and the download are audited
        assertThat(ADMIN.queryForList("""
                select (change ->> 'report') || ':' || (change ->> 'rows') from audit.audit_event
                 where tenant_id = ? and action = 'PERSONAL_DATA_EXPORTED' and change ->> 'mode' = 'BACKGROUND'
                 order by occurred_at, id""", String.class, w.tenant()))
                .containsExactlyInAnyOrder("hr.employee_roster:2", "hr.employees:1");
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where tenant_id = ? and change ->> 'event' = 'DOWNLOAD'
                   and change ->> 'report' = 'hr.employee_roster'""", Long.class, w.tenant())).isEqualTo(1);

        // after 7 days the file is gone and the link refused
        String key = objectKey(w.tenant(), all);
        ADMIN.update("update saas.report_export set expires_at = now() - interval '1 minute' where id = ?::uuid", all);
        assertThat(exports.expire()).isEqualTo(1);
        assertThat(TestObjectStorage.contains(key)).isFalse();
        mvc.perform(get("/api/v1/saas/report-exports/" + all + "/download").with(as(w.admin())))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("export-not-ready"));
    }

    @Test
    void aRequesterWhoLostTheRightGetsAFailedExportAndNoData() throws Exception {
        World w = world("rx-lost");
        String queued = id(postJson(w.scoped(), "/api/v1/saas/report-exports/reports/hr.employee_roster", "{}")
                .andExpect(status().isAccepted()));
        ADMIN.update("delete from core.role_assignment where tenant_id = ? and user_id = ?", w.tenant(),
                w.scoped().userId());
        authCache.evictTenant(w.tenant());
        exports.drain();
        assertThat(ADMIN.queryForMap("select status, error_code, object_key from saas.report_export where id = ?::uuid",
                queued)).containsEntry("status", "FAILED").containsEntry("error_code", "not-found")
                .containsEntry("object_key", null);
    }

    @Test
    void aScheduleQueuesItsExportAsItsOwnerAndMovesToTheNextSlot() throws Exception {
        World w = world("rx-sched");
        String sched = id(postJson(w.admin(), "/api/v1/saas/report-schedules", """
                {"name":"Danh sách hằng tuần","reportCode":"hr.employee_roster","format":"xlsx",
                 "frequency":"WEEKLY","dayOfWeek":1,"runTime":"07:30"}""").andExpect(status().isCreated())
                .andExpect(jsonPath("$.active").value(true)).andExpect(jsonPath("$.nextRunAt").isNotEmpty())
                .andExpect(jsonPath("$.format").value("XLSX")));
        postJson(w.admin(), "/api/v1/saas/report-schedules", """
                {"name":"x","reportCode":"hr.employee_roster","frequency":"HOURLY"}""")
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("invalid-frequency"));
        postJson(w.admin(), "/api/v1/saas/report-schedules", """
                {"name":"x","reportCode":"hr.employee_roster","frequency":"MONTHLY","dayOfMonth":31}""")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid-day-of-month"));
        // a schedule is its owner's
        mvc.perform(get("/api/v1/saas/report-schedules").with(as(w.scoped()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
        mvc.perform(put("/api/v1/saas/report-schedules/" + sched).with(as(w.scoped()))
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"name":"mine","reportCode":"hr.employee_roster","frequency":"DAILY"}"""))
                .andExpect(status().isNotFound());

        // due: the runner queues one export as the owner and moves the schedule a week on
        ADMIN.update("update saas.report_schedule set next_run_at = now() - interval '1 minute' where id = ?::uuid",
                sched);
        assertThat(schedules.runOnce()).isTrue();
        assertThat(schedules.runOnce()).isFalse();
        assertThat(ADMIN.queryForObject("""
                select next_run_at > now() and next_run_at <= now() + interval '7 days'
                   and extract(isodow from next_run_at at time zone 'Asia/Ho_Chi_Minh') = 1
                   and to_char(next_run_at at time zone 'Asia/Ho_Chi_Minh', 'HH24:MI') = '07:30'
                  from saas.report_schedule where id = ?::uuid""", Boolean.class, sched)).isTrue();
        assertThat(exports.drain()).isGreaterThanOrEqualTo(1);
        mvc.perform(get("/api/v1/saas/report-exports").with(as(w.admin()))).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].scheduleId").value(sched)).andExpect(jsonPath("$[0].status").value("READY"))
                .andExpect(jsonPath("$[0].rowCount").value(2));
        mvc.perform(get("/api/v1/saas/report-schedules").with(as(w.admin()))).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].lastStatus").value("READY"));

        // pause, then run now by hand
        postJson(w.admin(), "/api/v1/saas/report-schedules/" + sched + "/active", "{\"active\":false}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.active").value(false))
                .andExpect(jsonPath("$.nextRunAt").doesNotExist());
        postJson(w.admin(), "/api/v1/saas/report-schedules/" + sched + "/run", "{}")
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.status").value("QUEUED"));
    }

    String schedule(TestUser owner, String name) throws Exception {
        String sched = id(postJson(owner, "/api/v1/saas/report-schedules", """
                {"name":"%s","reportCode":"hr.employee_roster","format":"xlsx","frequency":"DAILY","runTime":"07:00"}"""
                .formatted(name)).andExpect(status().isCreated()));
        ADMIN.update("update saas.report_schedule set next_run_at = now() - interval '1 minute' where id = ?::uuid",
                sched);
        return sched;
    }

    @Test
    void aScheduleWhoseOwnerMayNoLongerRunItIsPausedNotifiedAuditedAndNotResumed() throws Exception {
        World w = world("rx-pause");
        // the owner's account is deactivated
        String deactivated = schedule(w.scoped(), "Theo pháp nhân");
        ADMIN.update("update core.user_account set status = 'DEACTIVATED' where tenant_id = ? and id = ?", w.tenant(),
                w.scoped().userId());
        long exportsBefore = ADMIN.queryForObject("select count(*) from saas.report_export where tenant_id = ?",
                Long.class, w.tenant());
        assertThat(schedules.runOnce()).isTrue();
        assertThat(ADMIN.queryForMap("select active, next_run_at, last_status, paused_reason, paused_at is not null"
                + " as paused from saas.report_schedule where id = ?::uuid", deactivated))
                .containsEntry("active", false).containsEntry("next_run_at", null)
                .containsEntry("last_status", "PAUSED_OWNER_INELIGIBLE")
                .containsEntry("paused_reason", "user-DEACTIVATED").containsEntry("paused", true);
        assertThat(ADMIN.queryForObject("select count(*) from saas.report_export where tenant_id = ?", Long.class,
                w.tenant())).isEqualTo(exportsBefore);
        // a deactivated account receives no notice (the notification centre skips it); the pause is audited
        assertThat(ADMIN.queryForObject("select count(*) from audit.audit_event where tenant_id = ?"
                + " and action = 'REPORT_SCHEDULE_PAUSED' and object_id = ?::uuid", Long.class, w.tenant(), deactivated))
                .isEqualTo(1);
        // never resumed by the runner, even when the account is active again
        ADMIN.update("update core.user_account set status = 'ACTIVE' where tenant_id = ? and id = ?", w.tenant(),
                w.scoped().userId());
        assertThat(schedules.runOnce()).isFalse();
        assertThat(ADMIN.queryForObject("select active from saas.report_schedule where id = ?::uuid", Boolean.class,
                deactivated)).isFalse();
        mvc.perform(get("/api/v1/saas/report-schedules").with(as(w.scoped()))).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].lastStatus").value("PAUSED_OWNER_INELIGIBLE"))
                .andExpect(jsonPath("$[0].pausedReason").value("user-DEACTIVATED"))
                .andExpect(jsonPath("$[0].pausedAt").isNotEmpty());
        // the owner resumes it by hand: the pause is cleared
        postJson(w.scoped(), "/api/v1/saas/report-schedules/" + deactivated + "/active", "{\"active\":true}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.active").value(true))
                .andExpect(jsonPath("$.pausedReason").isEmpty()).andExpect(jsonPath("$.lastStatus").isEmpty());

        // the owner lost the permission to export the report: paused with the report's refusal
        String lost = schedule(w.admin(), "Toàn công ty");
        ADMIN.update("delete from core.role_assignment where tenant_id = ? and user_id = ?", w.tenant(),
                w.admin().userId());
        authCache.evictTenant(w.tenant());
        assertThat(schedules.runOnce()).isTrue();
        Map<String, Object> s = ADMIN.queryForMap(
                "select active, last_status, paused_reason from saas.report_schedule where id = ?::uuid", lost);
        assertThat(s).containsEntry("active", false).containsEntry("last_status", "PAUSED_OWNER_INELIGIBLE");
        assertThat((String) s.get("paused_reason")).isIn("not-found", "export-not-permitted", "forbidden");
        // the owner (still an active user) is told in-app; the notice names the schedule, no data
        Map<String, Object> notice = ADMIN.queryForMap("select title, body from core.notification where tenant_id = ?"
                + " and recipient_user_id = ? and event_code = 'saas.ReportSchedulePaused'", w.tenant(),
                w.admin().userId());
        assertThat(notice.get("title") + " " + notice.get("body")).contains("Toàn công ty").doesNotContain("Nguyễn");
        assertThat(ADMIN.queryForObject("select count(*) from audit.audit_event where tenant_id = ?"
                + " and action = 'REPORT_SCHEDULE_PAUSED' and object_id = ?::uuid", Long.class, w.tenant(), lost))
                .isEqualTo(1);
        assertThat(ADMIN.queryForObject("select count(*) from saas.report_export where tenant_id = ?", Long.class,
                w.tenant())).isEqualTo(exportsBefore);
    }

    @Test
    void theReadyNoticeHasTheReportNameThePeriodAndTheLinkOnly() throws Exception {
        World w = world("rx-mail");
        String sched = schedule(w.admin(), "Hằng ngày");
        assertThat(schedules.runOnce()).isTrue();
        assertThat(exports.drain()).isGreaterThanOrEqualTo(1);
        String exportId = ADMIN.queryForObject("select last_export_id::text from saas.report_schedule where id = ?::uuid",
                String.class, sched);
        Map<String, Object> n = ADMIN.queryForMap("select title, body, deep_link from core.notification"
                + " where tenant_id = ? and event_code = 'saas.ReportExportReady' and source_ref_id = ?::uuid",
                w.tenant(), exportId);
        String text = n.get("title") + "\n" + n.get("body");
        assertThat(text).doesNotContain("Nguyễn", "Trần", "Ánh", "Đức", "{{");
        assertThat(text).doesNotContainPattern("\\b2 (dòng|rows)\\b");
        assertThat(text).containsPattern("\\d{4}-\\d{2}-\\d{2}");   // the data period (run date: no period parameter)
        assertThat((String) n.get("deep_link")).isEqualTo("/saas/report-exports");
        // every channel's template (in-app and e-mail, vi and en) uses only the name, the period, the expiry and the link
        List<String> bodies = templates.all().stream().filter(t -> t.eventCode().equals("saas.ReportExportReady"))
                .map(t -> t.subject() + " " + t.body()).toList();
        assertThat(bodies).isNotEmpty().allSatisfy(b -> assertThat(
                java.util.regex.Pattern.compile("\\{\\{(\\w+)}}").matcher(b).results().map(m -> m.group(1)).toList())
                .isSubsetOf("report", "period", "expiresAt", "deepLink"));
    }

    @Autowired
    List<vn.yourhrm.shared.common.bus.BusConsumer> consumers;

    static vn.yourhrm.shared.common.bus.BusEvent runEvent(UUID tenant, UUID le, String runType, String status) {
        UUID runId = vn.yourhrm.shared.common.id.Ids.newId();
        String payload = """
                {"runId":"%s","runNo":"PR-1","legalEntityId":"%s","runType":"%s","status":"%s","periodMonth":"2026-11-01"}"""
                .formatted(runId, le, runType, status);
        return new vn.yourhrm.shared.common.bus.BusEvent(vn.yourhrm.shared.common.id.Ids.newId(),
                "pay.PayrollRunStatusChanged", 1, "pay", tenant, le, "payroll_run", runId, java.time.Instant.now(),
                LocalDate.of(2026, 11, 1), null, false, false, payload);
    }

    @Test
    void aScheduleOnPayrollCloseRunsWhenItsLegalEntitysRunIsApprovedOnlyOnce() throws Exception {
        World w = world("rx-close");
        UUID le2 = ADMIN.queryForObject("select id from core.legal_entity where tenant_id = ? and code = 'LE2'",
                UUID.class, w.tenant());
        postJson(w.admin(), "/api/v1/saas/report-schedules", """
                {"name":"x","reportCode":"hr.employee_roster","frequency":"ON_PAYROLL_CLOSE"}""")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("legal-entity-required"));
        String forA = id(postJson(w.admin(), "/api/v1/saas/report-schedules", """
                {"name":"Sau chốt lương A","reportCode":"hr.employee_roster","frequency":"ON_PAYROLL_CLOSE",
                 "legalEntityId":"%s"}""".formatted(w.le())).andExpect(status().isCreated())
                .andExpect(jsonPath("$.frequency").value("ON_PAYROLL_CLOSE"))
                .andExpect(jsonPath("$.legalEntityId").value(w.le().toString()))
                .andExpect(jsonPath("$.nextRunAt").doesNotExist()));
        String forB = id(postJson(w.admin(), "/api/v1/saas/report-schedules", """
                {"name":"Sau chốt lương B","reportCode":"hr.employee_roster","frequency":"ON_PAYROLL_CLOSE",
                 "legalEntityId":"%s"}""".formatted(le2)).andExpect(status().isCreated()));
        // the timed runner never picks an event-driven schedule
        assertThat(schedules.runOnce()).isFalse();

        var consumer = consumers.stream().filter(c -> c.name().equals("saas.ReportScheduleOnPayrollClose"))
                .findFirst().orElseThrow();
        var ctx = new vn.yourhrm.shared.common.tenancy.TenantContext(w.tenant(), null, null, "t", "vi-VN");
        var approvedA = runEvent(w.tenant(), w.le(), "REGULAR", "APPROVED");
        vn.yourhrm.shared.common.tenancy.TenantContext.callWith(ctx, () -> {
            consumer.handle(runEvent(w.tenant(), w.le(), "REGULAR", "SUBMITTED"));
            consumer.handle(runEvent(w.tenant(), w.le(), "COMPARISON", "APPROVED"));
            consumer.handle(approvedA);
            consumer.handle(approvedA);   // redelivered: deduped by the inbox
            return null;
        });
        assertThat(ADMIN.queryForList("select schedule_id::text from saas.report_export where tenant_id = ?"
                + " and schedule_id is not null", String.class, w.tenant())).containsExactly(forA);
        assertThat(ADMIN.queryForObject("select last_status from saas.report_schedule where id = ?::uuid",
                String.class, forB)).isNull();
        assertThat(exports.drain()).isGreaterThanOrEqualTo(1);
        mvc.perform(get("/api/v1/saas/report-schedules").with(as(w.admin()))).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == '" + forA + "')].lastStatus").value("READY"));
    }
}
