package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;
import vn.yourhrm.support.TestLegalParameters;

/**
 * US-PAY-113 (BR-PAY-123): the retention classes of payroll with their years from the Legal Parameter Service
 * (unresolved = kept), and the result lines of runs older than 36 months (D-03) archived with a hash, then read back on
 * the run screen after their monthly partition is dropped.
 */
class PayrollRetentionIT extends PayoutTestBase {

    static final LocalDate OLD = LocalDate.of(2021, 3, 1);

    @Test
    void policiesComeFromLegalParametersAndOldLinesAreReconstructedFromTheArchive() throws Exception {
        World w = world("pay-retention");
        UUID role = FIX.role(w.tenant(), "PAY_RET", false, PayrollPermissions.RETENTION_VIEW,
                PayrollPermissions.RETENTION_ARCHIVE, PayrollPermissions.RUN_VIEW);
        TestUser keeper = FIX.user(w.tenant(), "payout-ret-" + w.suffix() + "@test.local");
        FIX.assign(keeper, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        FIX.assign(w.otherLe(), role, "LEGAL_ENTITY", List.of(w.le2()), true, TestFixtures.EPOCH, null);

        // policies: resolved from LPS for the tenant, unresolved (kept) when the key is missing
        TestLegalParameters.define(w.tenant(), "RETENTION.PAYROLL_RECORD_YEARS", 10);
        TestLegalParameters.define(w.tenant(), "RETENTION.ACCOUNTING_DOCUMENT_YEARS", 10);
        mvc.perform(get("/api/v1/payroll/retention/policies").param("legalEntityId", w.le().toString())
                        .with(as(keeper))).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.category == 'PAYROLL_RESULT')].years").value(10))
                .andExpect(jsonPath("$[?(@.category == 'PAYROLL_RESULT')].archiveAfterMonths").value(36))
                .andExpect(jsonPath("$[?(@.category == 'GL_JOURNAL')].resolved").value(true))
                .andExpect(jsonPath("$[?(@.category == 'SI_RECORD')].resolved").value(false))
                .andExpect(jsonPath("$[?(@.category == 'SI_RECORD')].anchor").value("EMPLOYMENT_END"));
        mvc.perform(get("/api/v1/payroll/retention/policies").param("legalEntityId", w.le().toString())
                .with(as(w.otherLe()))).andExpect(status().isNotFound());

        // an approved run of March 2021 with its lines in their own monthly partition
        ADMIN.execute("call sys.create_range_partitions('pay.result_line', 'month', '" + OLD + "', 1)");
        ADMIN.execute("call sys.create_range_partitions('pay.run_input_snapshot', 'year', '" + OLD + "', 1)");
        ADMIN.execute("call sys.create_range_partitions('pay.result_archive', 'year', '" + OLD + "', 1)");
        UUID period = RunFixtures.period(ADMIN, w.tenant(), w.group(), OLD, OLD.plusMonths(1).minusDays(1));
        UUID oldRun = RunFixtures.run(ADMIN, w.tenant(), w.group(), period, w.le(), "CALCULATED");
        UUID unit = ADMIN.queryForObject("select org_unit_id from pay.employee_pay_profile where employment_id = ?",
                UUID.class, w.emps().get(0).employee().employmentId());
        Emp a = result(w.tenant(), w.le(), oldRun, unit, OLD, w.emps().get(0).no(), w.emps().get(0).employee(),
                "20000000", "2100000", "400000", "4300000", "400000");
        ADMIN.update("update pay.payroll_run set status = 'SUBMITTED', submitted_at = now() where id = ?", oldRun);
        ADMIN.update("update pay.payroll_run set status = 'APPROVED', approved_at = now() where id = ?", oldRun);
        String detail = "/api/v1/payroll/runs/" + oldRun + "/employees/" + a.employee().employmentId();
        String live = mvc.perform(get(detail).with(as(w.pay()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.lines.length()").value(6)).andReturn().getResponse().getContentAsString();

        // archiving: too recent refused, tenant-wide permission required, then idempotent
        postJson(keeper, "/api/v1/payroll/retention/archive", "{\"beforeMonth\":\"2027-01-01\"}")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("archive-too-recent"));
        postJson(w.otherLe(), "/api/v1/payroll/retention/archive", "{\"beforeMonth\":\"2022-01-01\"}")
                .andExpect(status().isForbidden());
        postJson(keeper, "/api/v1/payroll/retention/archive", "{\"beforeMonth\":\"2022-01-01\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.runs").value(1))
                .andExpect(jsonPath("$.employees").value(1));
        postJson(keeper, "/api/v1/payroll/retention/archive", "{\"beforeMonth\":\"2022-01-01\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.runs").value(0));
        assertThat(ADMIN.queryForObject("select line_count from pay.result_archive where run_id = ?", Integer.class,
                oldRun)).isEqualTo(6);
        assertThat(ADMIN.queryForObject("select count(*) from audit.audit_event where tenant_id = ? and action ="
                + " 'ARCHIVE' and object_type = 'result_archive'", Integer.class, w.tenant())).isEqualTo(1);

        // the monthly partition is detached and dropped: the screen reads the same lines from the archive
        ADMIN.execute("alter table pay.result_line detach partition pay.result_line_p202103");
        ADMIN.execute("drop table pay.result_line_p202103");
        String archived = mvc.perform(get(detail).with(as(w.pay()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.lines.length()").value(6))
                .andExpect(jsonPath("$.lines[?(@.componentCode == 'NET_PAY')].amount").value(17500000.0))
                .andReturn().getResponse().getContentAsString();
        assertThat(com.jayway.jsonpath.JsonPath.<List<Object>>read(archived, "$.lines"))
                .isEqualTo(com.jayway.jsonpath.JsonPath.<List<Object>>read(live, "$.lines"));
    }

    /**
     * BR-PAY-123 (P21-02): the nightly job archives the result lines of frozen runs older than 36 months and reports
     * the records whose retention period has ended (never deletes them) and the classes left unresolved.
     */
    @Test
    void theNightlyJobArchivesOldResultsAndReviewsRetention() throws Exception {
        LocalDate may = LocalDate.of(2021, 5, 1);
        World w = world("pay-retention-job");
        UUID role = FIX.role(w.tenant(), "PAY_JOB", false, PayrollPermissions.JOB_RUN, PayrollPermissions.JOB_VIEW);
        TestUser ops = FIX.user(w.tenant(), "payout-job-" + w.suffix() + "@test.local");
        FIX.assign(ops, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        // a short period for the test only, so a 2021 run is past it
        TestLegalParameters.define(w.tenant(), "RETENTION.PAYROLL_RECORD_YEARS", 5);

        ADMIN.execute("call sys.create_range_partitions('pay.result_line', 'month', '" + may + "', 1)");
        ADMIN.execute("call sys.create_range_partitions('pay.run_input_snapshot', 'year', '" + may + "', 1)");
        ADMIN.execute("call sys.create_range_partitions('pay.result_archive', 'year', '" + may + "', 1)");
        UUID period = RunFixtures.period(ADMIN, w.tenant(), w.group(), may, may.plusMonths(1).minusDays(1));
        UUID oldRun = RunFixtures.run(ADMIN, w.tenant(), w.group(), period, w.le(), "CALCULATED");
        UUID unit = ADMIN.queryForObject("select org_unit_id from pay.employee_pay_profile where employment_id = ?",
                UUID.class, w.emps().get(0).employee().employmentId());
        result(w.tenant(), w.le(), oldRun, unit, may, w.emps().get(0).no(), w.emps().get(0).employee(),
                "20000000", "2100000", "400000", "4300000", "400000");
        ADMIN.update("update pay.payroll_run set status = 'SUBMITTED', submitted_at = now() where id = ?", oldRun);
        ADMIN.update("update pay.payroll_run set status = 'APPROVED', approved_at = now() where id = ?", oldRun);
        int runs = ADMIN.queryForObject("""
                select count(*) from pay.payroll_run where tenant_id = ? and status in ('APPROVED','PAID','CLOSED')
                   and (period_month + interval '1 month' - interval '1 day')::date
                       < (current_date - interval '5 years')::date""", Integer.class, w.tenant());

        postJson(ops, "/api/v1/payroll/jobs/nightly/run", "").andExpect(status().isOk())
                .andExpect(jsonPath("$.steps[0].failures.length()").value(0))
                .andExpect(jsonPath("$.steps[1].step").value("RESULT_ARCHIVE"))
                .andExpect(jsonPath("$.steps[1].count").value(1))
                .andExpect(jsonPath("$.steps[1].items[0].runs").value(1))
                .andExpect(jsonPath("$.steps[1].failures.length()").value(0))
                .andExpect(jsonPath("$.steps[2].step").value("RETENTION_REVIEW"))
                .andExpect(jsonPath("$.steps[2].failures.length()").value(0))
                .andExpect(jsonPath("$.steps[2].items[?(@.category == 'PAYROLL_RESULT' && @.legalEntityId == '"
                        + w.le() + "')].code").value("RETENTION_ENDED"))
                .andExpect(jsonPath("$.steps[2].items[?(@.category == 'PAYROLL_RESULT' && @.legalEntityId == '"
                        + w.le() + "')].records").value(runs))
                .andExpect(jsonPath("$.steps[2].items[?(@.category == 'PAYROLL_RESULT' && @.legalEntityId == '"
                        + w.le() + "')].oldestAnchor").value("2021-05-31"))
                .andExpect(jsonPath("$.steps[2].items[?(@.category == 'SI_RECORD' && @.legalEntityId == '"
                        + w.le() + "')].code").value("RETENTION_UNRESOLVED"));
        assertThat(ADMIN.queryForObject("select line_count from pay.result_archive where run_id = ?", Integer.class,
                oldRun)).isEqualTo(6);
        // reported, never deleted
        assertThat(runStatus(oldRun)).isEqualTo("APPROVED");
        // idempotent: nothing left to archive
        postJson(ops, "/api/v1/payroll/jobs/nightly/run", "").andExpect(status().isOk())
                .andExpect(jsonPath("$.steps[1].count").value(0));
    }

    static String runStatus(UUID run) {
        return ADMIN.queryForObject("select status from pay.payroll_run where id = ?", String.class, run);
    }
}
