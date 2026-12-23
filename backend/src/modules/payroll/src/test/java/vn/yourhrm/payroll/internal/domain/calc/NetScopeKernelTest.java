package vn.yourhrm.payroll.internal.domain.calc;

import static org.assertj.core.api.Assertions.assertThat;
import static vn.yourhrm.payroll.internal.domain.calc.PayrollKernelTest.JAN1;
import static vn.yourhrm.payroll.internal.domain.calc.PayrollKernelTest.JAN31;
import static vn.yourhrm.payroll.internal.domain.calc.PayrollKernelTest.TAXABLE;
import static vn.yourhrm.payroll.internal.domain.calc.PayrollKernelTest.d;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.ComponentDef;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.ContractAllowance;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.Employee;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.NetScope;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.Period;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.SalaryTerms;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.Settings;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.VariableInput;
import vn.yourhrm.payroll.internal.domain.component.CalcMethod;
import vn.yourhrm.payroll.internal.domain.component.ComponentType;
import vn.yourhrm.payroll.internal.domain.component.GrossNetScope;
import vn.yourhrm.payroll.internal.domain.component.NonProratedRule;
import vn.yourhrm.payroll.internal.domain.component.ProrationBasis;
import vn.yourhrm.payroll.internal.domain.component.RoundingRule;
import vn.yourhrm.payroll.internal.domain.component.TreatmentFlags;

/**
 * BR-PAY-021 (Phase 2): the net scope of a NET employee configured per component. Without a scope the kernel keeps the
 * fixed Phase 1 scope (R2-19, covered by {@link PayrollKernelTest}); with one, exactly the listed components are
 * guaranteed net besides the base salary, everything else is paid gross on top. Legal values: BRD §5 examples
 * {@code [verify-legal]}.
 */
class NetScopeKernelTest {

    static final String AGREED = "17460000";

    static final TreatmentFlags FLAGS = new TreatmentFlags(TAXABLE,
            new TreatmentFlags.Bases(false, false, false, false, false, false),
            new TreatmentFlags.Proration(true, ProrationBasis.STD_DAYS, NonProratedRule.FULL, d("15")),
            new TreatmentFlags.GrossNet(GrossNetScope.BOTH, false));

    static CalcResult run(NetScope scope, List<ContractAllowance> allowances, List<VariableInput> inputs) {
        Period p = new Period(JAN1, JAN31, d("21"), d("168"), day -> day.getDayOfWeek() != DayOfWeek.SATURDAY
                && day.getDayOfWeek() != DayOfWeek.SUNDAY, List.of());
        Employee e = new Employee(JAN1.minusYears(1), null, "RESIDENT", null, 0, true,
                Set.of("SI", "HI", "UI", "OA_OD"), "I", Map.of(), false, false, null);
        Map<String, ComponentDef> comps = new LinkedHashMap<>();
        comps.put("ALW_HOUSE", new ComponentDef("ALW_HOUSE", "Phụ cấp nhà ở", ComponentType.ALLOWANCE,
                CalcMethod.FIXED, null, null, FLAGS, RoundingRule.DEFAULT, 10, true, false));
        comps.put("BONUS", new ComponentDef("BONUS", "Thưởng", ComponentType.EARNING, CalcMethod.MANUAL, null, null,
                FLAGS, RoundingRule.DEFAULT, 20, false, false));
        Map<String, Object> law = PayrollKernelTest.law();
        SalaryTerms net = new SalaryTerms(JAN1.minusYears(1), null, "NET", "MONTHLY", d(AGREED), d(AGREED), null,
                null, allowances);
        return PayrollKernel.calculate(new CalcInput(p, e, List.of(net), List.of(), inputs, comps,
                (key, asOf) -> Optional.ofNullable(law.get(key)), null,
                new Settings(Map.of(), null, null, scope), null, null));
    }

    @Test
    void withoutAScopeTheFixedPhaseOneScopeApplies() {
        CalcResult p1 = run(null, List.of(), List.of());
        assertThat(p1.grossedUp().base()).isEqualByComparingTo("20000000");
        assertThat(p1.totals().net()).isEqualByComparingTo(AGREED);
    }

    @Test
    void aBonusInTheScopeIsGuaranteedNet() {
        List<VariableInput> bonus = List.of(new VariableInput("BONUS", d("5000000"), null));
        CalcResult gross = run(null, List.of(), bonus);
        // P1: the bonus is gross, taxed on top of the agreed net
        assertThat(gross.totals().net()).isLessThan(d(AGREED).add(d("5000000")));
        CalcResult guaranteed = run(new NetScope(Set.of("BONUS"), "PAY_GROUP"), List.of(), bonus);
        BigDecimal expected = d(AGREED).add(d("5000000"));
        assertThat(guaranteed.totals().net()).isGreaterThanOrEqualTo(expected);
        assertThat(guaranteed.totals().net().subtract(expected)).isLessThanOrEqualTo(BigDecimal.ONE);
        assertThat(guaranteed.grossedUp().base()).isGreaterThan(gross.grossedUp().base());
    }

    @Test
    void anAllowanceLeftOutOfTheScopeIsPaidGrossOnTop() {
        List<ContractAllowance> house = List.of(new ContractAllowance("ALW_HOUSE", d("1000000"), false));
        CalcResult p1 = run(null, house, List.of());
        BigDecimal p1Expected = d(AGREED).add(d("1000000"));
        assertThat(p1.totals().net().subtract(p1Expected).abs()).isLessThanOrEqualTo(BigDecimal.ONE);
        CalcResult baseOnly = run(new NetScope(Set.of(), "TENANT"), house, List.of());
        assertThat(baseOnly.totals().net()).isLessThan(p1Expected.subtract(BigDecimal.ONE));
        assertThat(baseOnly.totals().net()).isGreaterThan(d(AGREED));
    }

    @Test
    void theScopeIsKeptInTheSnapshotSettings() {
        Settings s = new Settings(Map.of(), null, null).withNetScope(new NetScope(Set.of("BONUS"), "SALARY_RECORD"));
        assertThat(s.netScope().includes("BONUS")).isTrue();
        assertThat(s.netScope().includes("ALW_HOUSE")).isFalse();
        assertThat(new Settings(Map.of()).netScope()).isNull();
    }
}
