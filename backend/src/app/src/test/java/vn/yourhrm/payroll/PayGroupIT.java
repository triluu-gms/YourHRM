package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.sql.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * US-PAY-018/019/020 through the REST API as {@code yhrm_app_pay}: pay groups, the generated and published pay
 * calendar ({@code pay.PayCalendarPublished} in the outbox and handed to T&amp;A, which opens its attendance periods with
 * the standard-day method), deadlines in working days of the legal entity's holiday calendar, the structure lock,
 * republication of open periods and the effective-dated method change.
 */
class PayGroupIT extends IntegrationTest {

    static final String BASE = "/api/v1/payroll/pay-groups";

    record World(UUID tenant, UUID le, UUID otherLe, TestUser admin, TestUser viewer, TestUser otherLeAdmin) {
    }

    World world(String slug) {
        UUID tenant = FIX.tenant(slug);
        String suffix = tenant.toString().substring(24);
        UUID le = FIX.legalEntity(tenant, "LE1");
        UUID otherLe = FIX.legalEntity(tenant, "LE2");
        UUID adminRole = FIX.role(tenant, "PAY_GROUP_ADMIN", false, PayrollPermissions.PAYGROUP_VIEW,
                PayrollPermissions.PAYGROUP_UPDATE, PayrollPermissions.CALENDAR_PUBLISH);
        UUID viewRole = FIX.role(tenant, "PAY_GROUP_VIEWER", false, PayrollPermissions.PAYGROUP_VIEW);
        TestUser admin = FIX.user(tenant, "pg-admin-" + suffix + "@test.local");
        TestUser viewer = FIX.user(tenant, "pg-viewer-" + suffix + "@test.local");
        TestUser other = FIX.user(tenant, "pg-other-" + suffix + "@test.local");
        FIX.assign(admin, adminRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        FIX.assign(viewer, viewRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        FIX.assign(other, adminRole, "LEGAL_ENTITY", List.of(otherLe), true, TestFixtures.EPOCH, null);
        holidays(tenant, le, "2027-01-27", "2027-02-08", "2027-02-09", "2027-02-10");
        return new World(tenant, le, otherLe, admin, viewer, other);
    }

    /** A tenant holiday calendar assigned to the whole legal entity. */
    static void holidays(UUID tenant, UUID le, String... dates) {
        UUID cal = Ids.newId();
        ADMIN.update("""
                insert into att.holiday_calendar (tenant_id, id, code, name_vi, name_en, source)
                values (?, ?, ?, 'Lịch lễ', 'Holidays', 'CUSTOM')""", tenant, cal, "HC-" + cal.toString()
                .substring(24));
        for (String d : dates) {
            ADMIN.update("""
                    insert into att.holiday_date (tenant_id, calendar_id, holiday_date, day_type, holiday_code, name_vi)
                    values (?, ?, ?, 'COMPANY', null, 'Nghỉ')""", tenant, cal, Date.valueOf(d));
        }
        ADMIN.update("""
                insert into att.holiday_calendar_assignment (tenant_id, calendar_id, legal_entity_id, valid_from)
                values (?, ?, ?, date '2020-01-01')""", tenant, cal, le);
    }

    ResultActions send(TestUser user, String method, String path, String json) throws Exception {
        var builder = switch (method) {
            case "POST" -> post(BASE + path);
            case "PUT" -> put(BASE + path);
            default -> throw new IllegalArgumentException(method);
        };
        return mvc.perform(builder.with(as(user)).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    ResultActions read(TestUser user, String path) throws Exception {
        return mvc.perform(get(BASE + path).with(as(user)));
    }

    static String body(ResultActions r) throws Exception {
        return r.andReturn().getResponse().getContentAsString();
    }

    static String groupJson(UUID le, String code, String extra) {
        return """
                {"code":"%s","nameVi":"Văn phòng","legalEntityId":"%s","periodStartDay":26,"otCutoffDay":20,
                 "payDay":5,"payDayMonthOffset":1,"stdDayMethod":"FIXED_DAYS","stdDayValue":26%s}"""
                .formatted(code, le, extra);
    }

    UUID group(World w, String code) throws Exception {
        return UUID.fromString(JsonPath.read(body(send(w.admin(), "POST", "", groupJson(w.le(), code, ""))
                .andExpect(status().isCreated())), "$.id"));
    }

    int version(World w, UUID g) throws Exception {
        return JsonPath.read(body(read(w.admin(), "/" + g)), "$.version");
    }

    long outboxEvents(UUID tenant, UUID group) {
        return ADMIN.queryForObject("""
                select count(*) from pay.outbox_event
                 where tenant_id = ? and aggregate_id = ? and event_type = 'pay.PayCalendarPublished'""", Long.class,
                tenant, group);
    }

    Map<String, Object> attPeriod(UUID tenant, UUID group, String start) {
        return ADMIN.queryForMap("""
                select period_start::text as ps, period_end::text as pe, ot_period_start::text as os,
                       ot_period_end::text as oe, std_day_method as m, std_day_value as v,
                       close_deadline::text as cd, pay_period_id
                  from att.attendance_period where tenant_id = ? and pay_group_id = ? and period_start = ?""",
                tenant, group, Date.valueOf(start));
    }

    @Test
    void generateAndPublishOpensTheAttendancePeriodsWithTheMethod() throws Exception {
        World w = world("pay-group-publish");
        UUID g = group(w, "VP_HN");

        String draft = body(send(w.admin(), "POST", "/" + g + "/calendars/2027/generate", "{}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DRAFT"))
                .andExpect(jsonPath("$.warnings", hasSize(0)))
                .andExpect(jsonPath("$.periods", hasSize(12)))
                .andExpect(jsonPath("$.periods[0].periodMonth").value("2027-01-01"))
                .andExpect(jsonPath("$.periods[0].periodStart").value("2026-12-26"))
                .andExpect(jsonPath("$.periods[0].periodEnd").value("2027-01-25"))
                .andExpect(jsonPath("$.periods[0].otPeriodStart").value("2026-12-21"))
                .andExpect(jsonPath("$.periods[0].otPeriodEnd").value("2027-01-20"))
                // Mon 25/01 + 2 working days, Wed 27/01 is a holiday of the legal entity
                .andExpect(jsonPath("$.periods[0].attCloseDeadline").value("2027-01-28"))
                .andExpect(jsonPath("$.periods[0].approvalDeadline").value("2027-02-02"))
                .andExpect(jsonPath("$.periods[0].payDate").value("2027-02-05"))
                .andExpect(jsonPath("$.periods[0].stdDayMethod").value("FIXED_DAYS")));
        assertThat((List<?>) JsonPath.read(draft, "$.periods[0].warnings")).isEmpty();
        // a DRAFT is regenerated freely; nothing is published yet
        send(w.admin(), "POST", "/" + g + "/calendars/2027/generate", "{}").andExpect(status().isOk());
        assertThat(outboxEvents(w.tenant(), g)).isZero();

        send(w.admin(), "POST", "/" + g + "/calendars/2027/publish", "{}").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PUBLISHED"))
                .andExpect(jsonPath("$.publishedAt").isNotEmpty());
        assertThat(outboxEvents(w.tenant(), g)).isOne();
        String payload = ADMIN.queryForObject("""
                select payload::text from pay.outbox_event where tenant_id = ? and aggregate_id = ?""",
                String.class, w.tenant(), g);
        assertThat((List<?>) JsonPath.read(payload, "$.periods")).hasSize(12);
        assertThat((String) JsonPath.read(payload, "$.periods[0].stdDayMethod")).isEqualTo("FIXED_DAYS");
        assertThat(payload).doesNotContain("amount");

        // T&A opened its attendance periods from the calendar (ATT-C-18)
        assertThat(ADMIN.queryForObject("""
                select count(*) from att.attendance_period where tenant_id = ? and pay_group_id = ?""", Long.class,
                w.tenant(), g)).isEqualTo(12);
        Map<String, Object> jan = attPeriod(w.tenant(), g, "2026-12-26");
        assertThat(jan.get("pe")).isEqualTo("2027-01-25");
        assertThat(jan.get("os")).isEqualTo("2026-12-21");
        assertThat(jan.get("oe")).isEqualTo("2027-01-20");
        assertThat(jan.get("m")).isEqualTo("FIXED_DAYS");
        assertThat(jan.get("v").toString()).isEqualTo("26.00");
        assertThat(jan.get("cd")).isEqualTo("2027-01-28");

        send(w.admin(), "POST", "/" + g + "/calendars/2027/publish", "{}").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("pay-calendar-published"));
        send(w.admin(), "POST", "/" + g + "/calendars/2027/generate", "{}").andExpect(status().isConflict());
        // the next year continues without a gap
        send(w.admin(), "POST", "/" + g + "/calendars/2028/generate", "{}").andExpect(status().isOk())
                .andExpect(jsonPath("$.periods[0].periodStart").value("2027-12-26"));
        read(w.viewer(), "/" + g + "/calendars").andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)));
    }

    @Test
    void settingChangesRepublishOpenPeriodsButTheStructureIsLocked() throws Exception {
        World w = world("pay-group-change");
        UUID g = group(w, "NHA_MAY");
        send(w.admin(), "POST", "/" + g + "/calendars/2027/generate", "{}").andExpect(status().isOk());
        send(w.admin(), "POST", "/" + g + "/calendars/2027/publish", "{}").andExpect(status().isOk());

        // structure (start day) and method are locked once published
        send(w.admin(), "PUT", "/" + g, groupJson(w.le(), "NHA_MAY", ",\"version\":" + version(w, g))
                .replace("\"periodStartDay\":26", "\"periodStartDay\":1"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("pay-group-structure-locked"));
        send(w.admin(), "PUT", "/" + g, groupJson(w.le(), "NHA_MAY", ",\"version\":" + version(w, g))
                .replace("\"stdDayValue\":26", "\"stdDayValue\":24"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("std-day-method-needs-effective-date"));

        // a closed period keeps its dates; the open ones get the new pay day and are republished
        UUID marPeriod = ADMIN.queryForObject("""
                select id from pay.pay_period where tenant_id = ? and pay_group_id = ? and period_month = '2027-03-01'""",
                UUID.class, w.tenant(), g);
        ADMIN.update("""
                update pay.pay_period set status = 'CLOSED', input_cutoff_at = now(), closed_at = now()
                 where tenant_id = ? and pay_group_id = ? and period_month <= '2027-03-01'""", w.tenant(), g);
        send(w.admin(), "PUT", "/" + g, groupJson(w.le(), "NHA_MAY", ",\"version\":" + version(w, g))
                .replace("\"payDay\":5", "\"payDay\":10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.republishedYears[0]").value(2027))
                .andExpect(jsonPath("$.group.payDay").value(10));
        assertThat(ADMIN.queryForObject("select pay_date::text from pay.pay_period where tenant_id = ? and id = ?",
                String.class, w.tenant(), marPeriod)).isEqualTo("2027-04-05");
        assertThat(ADMIN.queryForObject("""
                select pay_date::text from pay.pay_period
                 where tenant_id = ? and pay_group_id = ? and period_month = '2027-04-01'""", String.class,
                w.tenant(), g)).isEqualTo("2027-05-10");
        assertThat(outboxEvents(w.tenant(), g)).isEqualTo(2);

        send(w.admin(), "PUT", "/" + g, groupJson(w.le(), "OTHER", ",\"version\":" + version(w, g)))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("pay-group-code-immutable"));
        send(w.admin(), "PUT", "/" + g, groupJson(w.le(), "NHA_MAY", ",\"version\":0"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("stale-version"));
    }

    @Test
    void theMethodChangesFromADateAndEarlierPeriodsKeepTheirs() throws Exception {
        World w = world("pay-group-method");
        UUID g = group(w, "KINH_DOANH");
        send(w.admin(), "POST", "/" + g + "/calendars/2027/generate", "{}").andExpect(status().isOk());
        send(w.admin(), "POST", "/" + g + "/calendars/2027/publish", "{}").andExpect(status().isOk());

        String changed = body(send(w.admin(), "POST", "/" + g + "/std-day-method", """
                {"stdDayMethod":"SCHEDULE_DAYS","effectiveFrom":"2027-06-26","version":%d}"""
                .formatted(version(w, g)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.group.stdDayMethod").value("SCHEDULE_DAYS"))
                .andExpect(jsonPath("$.group.stdDayValue").doesNotExist()));
        assertThat((List<?>) JsonPath.read(changed, "$.periodIds")).hasSize(6);

        String cal = body(read(w.admin(), "/" + g + "/calendars/2027"));
        assertThat((String) JsonPath.read(cal, "$.periods[5].stdDayMethod")).isEqualTo("FIXED_DAYS");
        assertThat((String) JsonPath.read(cal, "$.periods[6].stdDayMethod")).isEqualTo("SCHEDULE_DAYS");
        // T&A got both runs of the calendar: July on SCHEDULE_DAYS, June still FIXED_DAYS 26
        assertThat(attPeriod(w.tenant(), g, "2027-06-26").get("m")).isEqualTo("SCHEDULE_DAYS");
        assertThat(attPeriod(w.tenant(), g, "2027-06-26").get("v")).isNull();
        assertThat(attPeriod(w.tenant(), g, "2027-05-26").get("m")).isEqualTo("FIXED_DAYS");

        // a period already closed blocks a change that would reach it
        ADMIN.update("""
                update pay.pay_period set status = 'INPUT_CUTOFF', input_cutoff_at = now()
                 where tenant_id = ? and pay_group_id = ? and period_month = '2027-04-01'""", w.tenant(), g);
        send(w.admin(), "POST", "/" + g + "/std-day-method", """
                {"stdDayMethod":"FIXED_HOURS","stdDayValue":208,"effectiveFrom":"2027-03-26","version":%d}"""
                .formatted(version(w, g)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("std-day-method-period-in-use"))
                .andExpect(jsonPath("$.periods[0]").value("2027-04-01"));
        send(w.admin(), "POST", "/" + g + "/std-day-method", """
                {"stdDayMethod":"FIXED_HOURS","effectiveFrom":"2027-08-26","version":%d}""".formatted(version(w, g)))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("std-day-value-required"));
    }

    @Test
    void approvalDeadlineRemindersGoToThePayrollAdministrators() throws Exception {
        World w = world("pay-group-remind");
        UUID runRole = FIX.role(w.tenant(), "PAY_REMINDER", false, PayrollPermissions.REMINDER_RUN);
        FIX.assign(w.admin(), runRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        UUID g = group(w, "NHAC_HAN");
        send(w.admin(), "POST", "/" + g + "/calendars/2027/generate", "{}").andExpect(status().isOk());
        // a DRAFT calendar reminds nobody
        mvc.perform(post("/api/v1/payroll/reminders/run").param("date", "2027-01-29").with(as(w.admin())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.approvalDue").value(0));
        send(w.admin(), "POST", "/" + g + "/calendars/2027/publish", "{}").andExpect(status().isOk());

        // January's approval deadline is Tue 02/02/2027: reminded 2 days before (default) and on the day
        mvc.perform(post("/api/v1/payroll/reminders/run").param("date", "2027-01-31").with(as(w.admin())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.approvalDue").value(1))
                .andExpect(jsonPath("$.failures").value(0));
        mvc.perform(post("/api/v1/payroll/reminders/run").param("date", "2027-02-01").with(as(w.admin())))
                .andExpect(jsonPath("$.approvalDue").value(0));
        mvc.perform(post("/api/v1/payroll/reminders/run").param("date", "2027-02-02").with(as(w.admin())))
                .andExpect(jsonPath("$.approvalDue").value(1));
        assertThat(ADMIN.queryForObject("""
                select count(*) from core.notification where tenant_id = ? and recipient_user_id = ?
                   and event_code = 'pay.PayrollApprovalDue'""", Integer.class, w.tenant(),
                w.admin().userId())).isEqualTo(2);
        // the viewer holds no pay.paygroup.update and may not run the job
        mvc.perform(post("/api/v1/payroll/reminders/run").with(as(w.viewer()))).andExpect(status().isForbidden());
    }

    @Test
    void scopeAndValidation() throws Exception {
        World w = world("pay-group-scope");
        UUID g = group(w, "VP_HCM");
        // the viewer reads, never writes
        read(w.viewer(), "/" + g).andExpect(status().isOk()).andExpect(jsonPath("$.code").value("VP_HCM"));
        send(w.viewer(), "POST", "", groupJson(w.le(), "X1", "")).andExpect(status().isForbidden());
        send(w.viewer(), "POST", "/" + g + "/calendars/2027/generate", "{}").andExpect(status().isForbidden());
        // an administrator of another legal entity does not see the group and cannot create one in LE1
        read(w.otherLeAdmin(), "/" + g).andExpect(status().isNotFound());
        read(w.otherLeAdmin(), "").andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(0)));
        send(w.otherLeAdmin(), "POST", "", groupJson(w.le(), "X2", "")).andExpect(status().isForbidden());
        UUID x3 = UUID.fromString(JsonPath.read(body(send(w.otherLeAdmin(), "POST", "", groupJson(w.otherLe(), "X3", ""))
                .andExpect(status().isCreated())), "$.id"));
        // LE2 has no holiday calendar: its deadlines count Monday to Friday only, and the preview says so (P7-01)
        send(w.otherLeAdmin(), "POST", "/" + x3 + "/calendars/2027/generate", "{}").andExpect(status().isOk())
                .andExpect(jsonPath("$.warnings[0]").value("no-holiday-calendar"));

        send(w.admin(), "POST", "", groupJson(w.le(), "VP_HCM", "")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("pay-group-code-taken"));
        send(w.admin(), "POST", "", groupJson(w.le(), "bad code", "")).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid-pay-group-code"));
        send(w.admin(), "POST", "", groupJson(w.le(), "SM", ",\"frequency\":\"SEMI_MONTHLY\""))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("frequency-not-supported"));
        send(w.admin(), "POST", "/" + g + "/calendars/1999/generate", "{}")
                .andExpect(status().isUnprocessableContent());
        send(w.admin(), "POST", "/" + g + "/calendars/2027/publish", "{}").andExpect(status().isNotFound());
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where object_type = 'pay_group' and object_id = ?""",
                Integer.class, g)).isPositive();
    }

    static UUID bankAccount(UUID tenant, UUID le, String purpose, String status) {
        ADMIN.update("insert into core.bank (bank_code, short_name, name_vi) values ('TPAY', 'T', 'T') on conflict do nothing");
        UUID id = Ids.newId();
        ADMIN.update("""
                insert into core.legal_entity_bank_account (tenant_id, id, legal_entity_id, bank_code, account_no_enc,
                       account_no_last4, account_name, purpose, status)
                values (?, ?, ?, 'TPAY', decode('01', 'hex'), '1234', 'CTY', ?, ?)""", tenant, id, le, purpose, status);
        return id;
    }

    /** A workflow definition; {@code published} adds a published version from 2020 on. */
    static void workflowDefinition(UUID tenant, String processType, String code, boolean published) {
        ADMIN.update("""
                insert into core.process_type (process_type_code, owner_module, name_vi, name_en)
                values (?, split_part(?, '.', 1), ?, ?) on conflict do nothing""", processType, processType,
                processType, processType);
        UUID def = Ids.newId();
        ADMIN.update("""
                insert into core.workflow_definition (tenant_id, id, process_type_code, code, name_vi)
                values (?, ?, ?, ?, ?)""", tenant, def, processType, code, code);
        if (published) {
            ADMIN.update("""
                    insert into core.workflow_definition_version (tenant_id, workflow_definition_id, version_no, status,
                           steps, valid_from, published_at, content_sha256)
                    values (?, ?, 1, 'PUBLISHED',
                            '[{"step_key":"hr","name_vi":"HR","resolver":{"type":"ROLE_IN_SCOPE","roleCode":"HR_ADMIN"}}]',
                            date '2020-01-01', now(), 'x')""", tenant, def);
        }
    }

    @Test
    void payerAccountAndApprovalFlowAreCheckedAgainstCore() throws Exception {
        World w = world("pay-group-core-refs");
        UUID salary = bankAccount(w.tenant(), w.le(), "SALARY", "ACTIVE");
        UUID tax = bankAccount(w.tenant(), w.le(), "TAX", "ACTIVE");
        UUID inactive = bankAccount(w.tenant(), w.le(), "GENERAL", "INACTIVE");
        UUID otherLe = bankAccount(w.tenant(), w.otherLe(), "SALARY", "ACTIVE");
        workflowDefinition(w.tenant(), "pay.RUN_APPROVAL", "Pay-2-Step", true);
        workflowDefinition(w.tenant(), "pay.RUN_APPROVAL", "PAY_DRAFT_ONLY", false);
        workflowDefinition(w.tenant(), "hr.TEST_OTHER", "HR_FLOW", true);

        record Case(String extra, String code) {
        }
        for (Case c : List.of(
                new Case(",\"payerBankAccountId\":\"" + UUID.randomUUID() + "\"", "payer-bank-account-not-found"),
                new Case(",\"payerBankAccountId\":\"" + otherLe + "\"", "payer-bank-account-other-legal-entity"),
                new Case(",\"payerBankAccountId\":\"" + inactive + "\"", "payer-bank-account-inactive"),
                new Case(",\"payerBankAccountId\":\"" + tax + "\"", "payer-bank-account-purpose"),
                new Case(",\"approvalFlowCode\":\"NOPE\"", "approval-flow-not-found"),
                new Case(",\"approvalFlowCode\":\"pay-2-step\"", "approval-flow-not-found"),
                new Case(",\"approvalFlowCode\":\"HR_FLOW\"", "approval-flow-wrong-process-type"),
                new Case(",\"approvalFlowCode\":\"PAY_DRAFT_ONLY\"", "approval-flow-not-usable"))) {
            send(w.admin(), "POST", "", groupJson(w.le(), "REF", c.extra()))
                    .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value(c.code()));
        }
        String ok = ",\"payerBankAccountId\":\"" + salary + "\",\"approvalFlowCode\":\"Pay-2-Step\"";
        UUID g = UUID.fromString(JsonPath.read(body(send(w.admin(), "POST", "", groupJson(w.le(), "REF", ok))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.approvalFlowCode").value("Pay-2-Step"))), "$.id"));

        // a later deactivation in Core does not block unrelated edits; a new legal entity or account is checked
        ADMIN.update("update core.legal_entity_bank_account set status = 'INACTIVE' where tenant_id = ? and id = ?",
                w.tenant(), salary);
        send(w.admin(), "PUT", "/" + g, groupJson(w.le(), "REF", ok + ",\"nameEn\":\"Office\",\"version\":"
                + version(w, g))).andExpect(status().isOk());
        send(w.admin(), "PUT", "/" + g, groupJson(w.otherLe(), "REF", ",\"payerBankAccountId\":\"" + salary
                + "\",\"version\":" + version(w, g))).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("payer-bank-account-other-legal-entity"));
        send(w.admin(), "PUT", "/" + g, groupJson(w.le(), "REF", ",\"payerBankAccountId\":\"" + inactive
                + "\",\"version\":" + version(w, g))).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("payer-bank-account-inactive"));
    }
}
