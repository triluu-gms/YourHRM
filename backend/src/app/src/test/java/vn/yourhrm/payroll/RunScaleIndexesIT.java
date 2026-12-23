package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.ConnectionCallback;
import vn.yourhrm.support.IntegrationTest;

/**
 * NFR-PAY-013 (Payroll P2 Dev2): the lookups of large runs that P2 adds - the employees of a run with a finding (close
 * blockers, exception report), the GL journal of a run, the reversal of a run, the scope / reversal / close-check rows
 * of a run - are served by tenant-leading indexes, so a 10,000-employee run of one of 50 legal entities never scans
 * the tenant's other runs. Checked with the planner told to avoid sequential scans (the tables are empty here).
 */
class RunScaleIndexesIT extends IntegrationTest {

    static String plan(String sql) {
        return ADMIN.execute((ConnectionCallback<String>) c -> {
            boolean auto = c.getAutoCommit();
            c.setAutoCommit(false);
            try (Statement s = c.createStatement()) {
                s.execute("set local enable_seqscan = off");
                List<String> lines = new ArrayList<>();
                try (ResultSet rs = s.executeQuery("explain " + sql)) {
                    while (rs.next()) {
                        lines.add(rs.getString(1));
                    }
                }
                return String.join("\n", lines);
            } finally {
                c.rollback();
                c.setAutoCommit(auto);
            }
        });
    }

    static final String T = "'00000000-0000-0000-0000-000000000001'";
    static final String R = "'00000000-0000-0000-0000-000000000002'";

    @Test
    void theHotLookupsOfLargeRunsUseTenantLeadingIndexes() {
        assertThat(plan("select id from pay.run_employee where tenant_id = " + T + " and run_id = " + R
                + " and status in ('WARNING','EXCEPTION','ERROR')")).contains("run_employee_flagged_ix");
        assertThat(plan("select id from pay.gl_journal where tenant_id = " + T + " and run_id = " + R))
                .contains("gl_journal_run_ix");
        assertThat(plan("select id from pay.payroll_run where tenant_id = " + T + " and reverses_run_id = " + R))
                .contains("payroll_run_reverses_ix");
        assertThat(plan("select id from pay.run_scope where tenant_id = " + T + " and run_id = " + R))
                .contains("run_scope_run_uq");
        assertThat(plan("select id from pay.run_reversal where tenant_id = " + T + " and original_run_id = " + R
                + " and status = 'PENDING'")).contains("run_reversal_open_uq");
        assertThat(plan("select id from pay.close_block_check where tenant_id = " + T + " and run_id = " + R))
                .contains("close_block_check_run_ix");
        assertThat(plan("select id from pay.bonus_eligibility where tenant_id = " + T + " and employment_id = " + R
                + " and bonus_year = 2027")).contains("bonus_eligibility_employment_ix");
    }
}
