package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import vn.yourhrm.attendance.api.AttendancePeriodClosed;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.payroll.internal.domain.run.RunChunks;

/**
 * NFR-PAY-012 / NFR-PAY-013 (Payroll P2 Dev2), tag {@code perf} (run with {@code ./gradlew :app:perfTest
 * --tests '*PayrollRunPerfIT' -Dperf.payEmployees=500}; see tests/performance/README.md).
 *
 * <p>NFR-PAY-012: a C&amp;B officer completes the monthly run of 500 employees without exceptions in under 30 minutes
 * of hands-on work. The test drives the whole operator path through the API - create, calculate, exception report,
 * submit, two approvals, paid, close - counts the operator actions (8) and times what the system spends on them; the
 * system share must stay under {@code perf.systemBudgetMinutes} (default 5) scaled to 500 employees, which leaves the
 * human the rest of the 30 minutes. NFR-PAY-013 (10,000 employees per legal entity, 50 legal entities): the same path
 * with {@code -Dperf.payEmployees=10000} (chunks of {@value RunChunks#DEFAULT_SIZE}); runs are per pay group / legal
 * entity and every hot index leads with the tenant (see {@code RunScaleIndexesIT}).</p>
 */
@Tag("perf")
class PayrollRunPerfIT extends RunWorldSupport {

    @org.springframework.beans.factory.annotation.Autowired
    vn.yourhrm.payroll.internal.application.run.RunCalculator calculator;

    /** NFR-PAY-001 (P2C): chunks calculated at the same time ({@code yhrm.payroll.calc.parallelism}). */
    static int parallelism() {
        return Integer.getInteger("perf.payParallelism", 1);
    }

    static int employees() {
        return Integer.getInteger("perf.payEmployees", 500);
    }

    static Duration budget() {
        long minutes = Long.getLong("perf.systemBudgetMinutes", 5);
        return Duration.ofMillis(Duration.ofMinutes(minutes).toMillis() * Math.max(employees(), 1) / 500);
    }

    static boolean enforce() {
        return !"false".equalsIgnoreCase(System.getProperty("perf.enforce", "true"));
    }

    /**
     * {@link #closeAttendance} sends one statement per line; past a few hundred statements the JDBC driver syncs in
     * between, which commits the result header and seals it before the remaining lines arrive. The perf seed inserts
     * the lines in a single statement instead.
     */
    void closeAttendanceInOneStatement(World w, LocalDate start, int workedDays) throws Exception {
        LocalDate end = start.plusMonths(1).minusDays(1);
        UUID payPeriod = period(w, start);
        UUID attPeriod = Ids.newId();
        UUID attResult = Ids.newId();
        String sha = "b".repeat(64);
        String emps = String.join(",", w.emps().stream().map(e -> "'" + e.employment() + "'").toList());
        ADMIN.execute("""
                begin;
                insert into att.attendance_period (tenant_id, id, legal_entity_id, pay_group_id, pay_period_id,
                       period_start, period_end, status, current_version, closed_at)
                values ('%1$s', '%2$s', '%3$s', '%4$s', '%5$s', '%6$s', '%7$s', 'CLOSED', 1, now());
                insert into att.attendance_result (tenant_id, id, period_id, period_start, result_version,
                       att_date_from, att_date_to, checksum_sha256)
                values ('%1$s', '%8$s', '%2$s', '%6$s', 1, '%6$s', '%7$s', '%9$s');
                insert into att.attendance_result_line (tenant_id, result_id, period_start, employment_id,
                       segment_from, segment_to, legal_entity_id, category_code, quantity, unit)
                select '%1$s', '%8$s', '%6$s', e, '%6$s', '%7$s', '%3$s', 'WORKED_DAYS', %10$d, 'DAY'
                  from unnest(array[%11$s]::uuid[]) e;
                commit;
                """.formatted(w.tenant(), attPeriod, w.le(), w.group(), payPeriod, start, end, attResult, sha,
                workedDays, emps));
        in(w.pay(), () -> events.publishEvent(new AttendancePeriodClosed(w.tenant(), w.le(), attPeriod, w.group(),
                start, end, attResult, 1, "PERIOD", null, "CLOSE", sha, w.emps().size(), 0)));
    }

    @Test
    void theMonthlyRunOf500EmployeesTakesTheOperatorEightActions() throws Exception {
        int n = employees();
        String[] salaries = new String[n];
        Arrays.fill(salaries, "15000000");
        long s0 = System.nanoTime();
        World w = world("pay-perf", salaries);
        closeAttendanceInOneStatement(w, JAN1, 26);
        System.out.printf("[perf] NFR-PAY-012 seed %d employees in %d ms%n", n, (System.nanoTime() - s0) / 1_000_000);

        Map<String, Long> steps = new LinkedHashMap<>();
        org.springframework.test.util.ReflectionTestUtils.setField(calculator, "parallelism", parallelism());
        System.out.printf("[perf] NFR-PAY-001 calculation parallelism %d%n", parallelism());
        long t = System.nanoTime();
        UUID run = run(w, JAN1, "REGULAR");
        t = step(steps, "create", t);
        calculate(w, run).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CALCULATED"))
                .andExpect(jsonPath("$.totals.headcount").value(n))
                .andExpect(jsonPath("$.chunkCount").value((n + RunChunks.DEFAULT_SIZE - 1) / RunChunks.DEFAULT_SIZE));
        t = step(steps, "calculate", t);
        mvc.perform(get(BASE + "/" + run + "/exceptions").with(as(w.pay()))).andExpect(status().isOk());
        t = step(steps, "exceptions", t);
        postJson(w.pay(), BASE + "/" + run + "/submit", "").andExpect(status().isOk());
        t = step(steps, "submit", t);
        decide(w.hr(), run);
        decide(w.owner(), run);
        t = step(steps, "approve(2)", t);
        postJson(w.pay(), BASE + "/" + run + "/paid", "{\"paidOn\":\"2027-02-05\"}").andExpect(status().isOk());
        t = step(steps, "paid", t);
        postJson(w.pay(), BASE + "/" + run + "/close", "").andExpect(status().isOk());
        step(steps, "close", t);

        long total = steps.values().stream().mapToLong(Long::longValue).sum();
        steps.forEach((k, v) -> System.out.printf("[perf] NFR-PAY-012 %-12s %8d ms%n", k, v));
        System.out.printf("[perf] NFR-PAY-012 %d employees: 8 operator actions, system time %d ms (budget %d ms),"
                + " %d ms/employee%n", n, total, budget().toMillis(), total / Math.max(n, 1));
        org.springframework.test.util.ReflectionTestUtils.setField(calculator, "parallelism", 1);
        assertThat(PayrollRunIT.runStatus(run)).isEqualTo("CLOSED");
        if (enforce()) {
            assertThat(Duration.ofMillis(total)).as("system time of the operator path").isLessThanOrEqualTo(budget());
        }
    }

    private static long step(Map<String, Long> steps, String name, long start) {
        long now = System.nanoTime();
        steps.put(name, (now - start) / 1_000_000);
        return now;
    }
}
