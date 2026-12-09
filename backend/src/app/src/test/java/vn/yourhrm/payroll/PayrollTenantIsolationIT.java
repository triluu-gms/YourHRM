package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import vn.yourhrm.payroll.api.PayrollLegalPackJobs;
import vn.yourhrm.payroll.api.PayrollLegalPackJobs.AffectedRun;
import vn.yourhrm.payroll.api.PayrollLegalPackJobs.Summary;
import vn.yourhrm.shared.common.legal.LegalParameterPackPublished;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.PostgresTestDatabase;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * US-PAY-112 / NFR-PAY-005: tenant isolation of payroll, as a negative test in CI.
 * <ul>
 * <li>RLS: every table of schema {@code pay} has row-level security enabled AND forced; the login role
 * {@code yhrm_app_pay} sees nothing without a tenant context, only its tenant's rows with one, and cannot write a row
 * of another tenant.</li>
 * <li>API: a user of tenant B with every payroll permission tenant-wide gets 404 on tenant A's run, results, bank file
 * and GL journal, and does not see them in lists.</li>
 * <li>Jobs: a job delivered in tenant B's context (the legal pack job) never reaches tenant A's runs.</li>
 * <li>Exports: a file is rendered from the tenant's own rows only (B cannot download A's bank file or journal).</li>
 * </ul>
 */
class PayrollTenantIsolationIT extends PayoutTestBase {

    @Autowired
    PayrollLegalPackJobs legalPackJobs;

    @Test
    void everyPayTableHasForcedRowLevelSecurity() {
        List<String> tables = ADMIN.queryForList("""
                select c.relname from pg_class c join pg_namespace n on n.oid = c.relnamespace
                 where n.nspname = 'pay' and c.relkind in ('r', 'p') and not c.relispartition
                   and not (c.relrowsecurity and c.relforcerowsecurity)
                   and c.relname <> 'flyway_schema_history'   -- migration bookkeeping, owner-only (ADR-0031)
                 order by 1""", String.class);
        assertThat(tables).as("pay tables without ENABLE + FORCE row level security").isEmpty();
        assertThat(ADMIN.queryForObject("""
                select count(*) from pg_class c join pg_namespace n on n.oid = c.relnamespace
                 where n.nspname = 'pay' and c.relkind in ('r', 'p') and not c.relispartition""", Integer.class))
                .isGreaterThan(60);
    }

    @Test
    void theAppRoleSeesOnlyTheTenantOfItsContext() throws Exception {
        World a = world("pay-iso-a");
        World b = world("pay-iso-b");
        try (Connection c = DriverManager.getConnection(PostgresTestDatabase.jdbcUrl(), PostgresTestDatabase.PAY_ROLE,
                PostgresTestDatabase.PAY_PASSWORD)) {
            // no context: nothing, fail closed
            assertThat(count(c, "pay.payroll_run")).isZero();
            assertThat(count(c, "pay.result_line")).isZero();
            assertThat(count(c, "pay.run_employee")).isZero();
            c.setAutoCommit(false);
            try (Statement s = c.createStatement()) {
                s.execute("select set_config('app.tenant_id', '" + a.tenant() + "', true)");
            }
            for (String t : List.of("pay.payroll_run", "pay.run_employee", "pay.result_line", "pay.pay_group",
                    "pay.employee_pay_profile")) {
                try (Statement s = c.createStatement();
                        ResultSet rs = s.executeQuery("select count(*), count(*) filter (where tenant_id <> '"
                                + a.tenant() + "') from " + t)) {
                    rs.next();
                    assertThat(rs.getLong(1)).as(t).isPositive();
                    assertThat(rs.getLong(2)).as(t + " rows of another tenant").isZero();
                }
            }
            // a row of tenant B written in tenant A's context is refused by the RLS check
            try (PreparedStatement p = c.prepareStatement("""
                    insert into pay.pay_group (tenant_id, code, name, legal_entity_id, pay_day, std_day_method,
                           std_day_value) values (?, 'X', 'x', ?, 5, 'FIXED_DAYS', 26)""")) {
                p.setObject(1, b.tenant());
                p.setObject(2, b.le());
                assertThatThrownBy(p::executeUpdate).hasMessageContaining("row-level security");
            }
            c.rollback();
        }
    }

    @Test
    void anotherTenantGets404OnRunsFilesAndJournalsAndItsJobsStayInItsTenant() throws Exception {
        World a = world("pay-iso-api-a");
        UUID tenantB = FIX.tenant("pay-iso-api-b");
        UUID roleB = FIX.role(tenantB, "PAY_ALL", false, PAY_PERMS);
        TestUser userB = FIX.user(tenantB, "pay-iso-b-" + tenantB.toString().substring(24) + "@test.local");
        FIX.assign(userB, roleB, "TENANT", List.of(), true, TestFixtures.EPOCH, null);

        // tenant A's files
        String tpl = JsonPath.read(postJson(a.pay(), "/api/v1/payroll/bank-file-templates", """
                {"code":"ISO","bankCode":"%s","name":"ISO","fileFormat":"CSV",
                 "layout":{"detail":[{"name":"TK","source":"ACCOUNT_NO"},{"name":"Tien","source":"AMOUNT"}]}}"""
                .formatted(a.payBank())).andExpect(status().isCreated()).andReturn().getResponse()
                .getContentAsString(), "$.id");
        String gen = postJson(a.pay(), "/api/v1/payroll/runs/" + a.run() + "/bank-files",
                "{\"templateId\":\"" + tpl + "\"}").andExpect(status().isCreated()).andReturn().getResponse()
                .getContentAsString();
        String file = JsonPath.read(gen, "$.files[0].id");
        for (String[] m : new String[][] {{"BASE_SALARY", "642", "334"}, {"SI_EE", "334", "3383"},
                {"PIT", "334", "3335"}, {"SI_ER", "642", "3383"}, {"TU_ER", "642", "3382"},
                {"NET_PAY", "334", "112"}}) {
            postJson(a.pay(), "/api/v1/payroll/gl-mappings", """
                    {"legalEntityId":"%s","componentCode":"%s","debitAccount":"%s","creditAccount":"%s",
                     "validFrom":"2027-01-01"}""".formatted(a.le(), m[0], m[1], m[2])).andExpect(status().isCreated());
        }
        String journal = JsonPath.read(postJson(a.pay(), "/api/v1/payroll/runs/" + a.run() + "/gl-journals", "{}")
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.journal.id");

        // tenant B: nothing of A, by id or in lists
        mvc.perform(get("/api/v1/payroll/runs/" + a.run()).with(as(userB))).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/payroll/runs/" + a.run() + "/employees").with(as(userB)))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/payroll/runs").with(as(userB))).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get("/api/v1/payroll/bank-files/" + file).with(as(userB))).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/payroll/bank-files/" + file + "/content").with(as(userB)))
                .andExpect(status().isNotFound());
        postJson(userB, "/api/v1/payroll/runs/" + a.run() + "/bank-files", "{\"templateId\":\"" + tpl + "\"}")
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/payroll/gl-journals/" + journal + "/file").with(as(userB)))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/payroll/bank-file-templates/" + tpl).with(as(userB)))
                .andExpect(status().isNotFound());
        // A still reads its own
        mvc.perform(get("/api/v1/payroll/bank-files/" + file + "/content").with(as(a.pay())))
                .andExpect(status().isOk());

        // a job delivered in B's context never touches A's runs; in A's it does
        LegalParameterPackPublished pack = new LegalParameterPackPublished(2, 1, Set.of("PIT.BRACKETS"),
                List.of(LocalDate.of(2027, 1, 1)));
        Summary inB = TenantContext.callWith(new TenantContext(tenantB, null, null, "iso", null),
                () -> legalPackJobs.onLegalPackPublished(pack));
        assertThat(inB.retroCandidates()).isEmpty();
        Summary inA = TenantContext.callWith(new TenantContext(a.tenant(), null, null, "iso", null),
                () -> legalPackJobs.onLegalPackPublished(pack));
        List<UUID> ids = new ArrayList<>(inA.retroCandidates().stream().map(AffectedRun::runId).toList());
        assertThat(ids).containsExactly(a.run());
    }

    static long count(Connection c, String table) throws Exception {
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery("select count(*) from " + table)) {
            rs.next();
            return rs.getLong(1);
        }
    }
}
