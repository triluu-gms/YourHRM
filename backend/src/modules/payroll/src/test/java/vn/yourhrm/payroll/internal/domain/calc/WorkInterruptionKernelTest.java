package vn.yourhrm.payroll.internal.domain.calc;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.Employee;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.Interruption;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.Period;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.SalaryTerms;
import vn.yourhrm.payroll.internal.domain.calc.CalcResult.Line;

/**
 * Contract suspensions and temporary transfers in the kernel (US-PAY-053, decision P14-06). January 2027 has 21
 * working days (Monday to Friday); no timesheet; legal values are examples [verify-legal].
 */
class WorkInterruptionKernelTest {

    static final LocalDate JAN1 = LocalDate.of(2027, 1, 1);
    static final LocalDate JAN31 = LocalDate.of(2027, 1, 31);

    static CalcResult run(String base, Interruption... interruptions) {
        Period p = new Period(JAN1, JAN31, new BigDecimal("21"), new BigDecimal("168"),
                d -> d.getDayOfWeek() != DayOfWeek.SATURDAY && d.getDayOfWeek() != DayOfWeek.SUNDAY, List.of());
        Employee e = new Employee(LocalDate.of(2020, 1, 1), null, "RESIDENT", null, 0, true,
                Set.of("SI", "HI", "UI", "OA_OD"), "I", Map.of(), false, false, null);
        List<SalaryTerms> salaries = List.of(new SalaryTerms(JAN1.minusYears(1), null, "GROSS", "MONTHLY",
                new BigDecimal(base), null, null, null, List.of()));
        Map<String, Object> law = PayrollKernelTest.law();
        CalcInput in = new CalcInput(p, e, salaries, List.of(), List.of(), Map.of(),
                (key, asOf) -> Optional.ofNullable(law.get(key)), null, null, null, null, null,
                List.of(interruptions));
        return PayrollKernel.calculate(in);
    }

    static Line line(CalcResult r, String code) {
        return r.lines().stream().filter(l -> l.code().equals(code)).findFirst().orElse(null);
    }

    @Test
    void aWholeMonthSuspensionStopsPayAndInsurance() {
        CalcResult r = run("21000000", new Interruption("SUSPENSION", LocalDate.of(2026, 12, 20), null, null, null,
                null, false));
        assertThat(line(r, KernelCodes.SUSPENSION_UNPAID).amount()).isEqualByComparingTo("-21000000");
        assertThat(line(r, KernelCodes.SUSPENSION_UNPAID).quantity()).isEqualByComparingTo("21");
        assertThat(r.totals().gross()).isEqualByComparingTo("0");
        assertThat(r.contributions()).filteredOn(c -> "SI".equals(c.type())).singleElement()
                .satisfies(c -> assertThat(c.status()).isEqualTo("NO_CONTRIBUTION"));
    }

    @Test
    void aPartialSuspensionTakesItsWorkingDaysShare() {
        CalcResult r = run("21000000", new Interruption("SUSPENSION", LocalDate.of(2027, 1, 18), JAN31, null, null,
                null, false));
        assertThat(line(r, KernelCodes.SUSPENSION_UNPAID).amount()).isEqualByComparingTo("-10000000");
        assertThat(r.totals().gross()).isEqualByComparingTo("11000000");
        assertThat(r.contributions()).filteredOn(c -> "SI".equals(c.type())).singleElement()
                .satisfies(c -> assertThat(c.status()).isEqualTo("CONTRIBUTE"));
    }

    @Test
    void aTemporaryTransferKeepsThePreviousWageThenTheFloor() {
        // previous 30M: 11 working days protected (to 15 Jan), then 85 % = 25.5M against the new 21M
        CalcResult r = run("21000000", new Interruption("TEMP_TRANSFER", JAN1, null, new BigDecimal("30000000"),
                LocalDate.of(2027, 1, 15), new BigDecimal("85"), true));
        Line top = line(r, KernelCodes.WAGE_PROTECTION);
        assertThat(top.amount()).isEqualByComparingTo("6857143");
        assertThat(top.quantity()).isEqualByComparingTo("21");
        assertThat(top.detail()).isEqualTo("TEMP_TRANSFER");
        assertThat(r.totals().gross()).isEqualByComparingTo("27857143");
    }

    @Test
    void theNewWageIsNeverBelowTheRegionalMinimum() {
        CalcResult r = run("4000000", new Interruption("TEMP_TRANSFER", JAN1, JAN31, new BigDecimal("5000000"), null,
                new BigDecimal("85"), true));
        assertThat(line(r, KernelCodes.WAGE_PROTECTION).amount()).isEqualByComparingTo("960000");
        CalcResult none = run("26000000", new Interruption("TEMP_TRANSFER", JAN1, JAN31,
                new BigDecimal("25000000"), null, new BigDecimal("85"), true));
        assertThat(line(none, KernelCodes.WAGE_PROTECTION)).isNull();
    }
}
