package vn.yourhrm.payroll.internal.domain.calc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.AttendanceLine;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.ComponentDef;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.ContractAllowance;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.Employee;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.Period;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.SalaryTerms;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.Settings;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.VariableInput;
import vn.yourhrm.payroll.internal.domain.calc.CalcResult.Line;
import vn.yourhrm.payroll.internal.domain.component.CalcMethod;
import vn.yourhrm.payroll.internal.domain.component.ComponentType;
import vn.yourhrm.payroll.internal.domain.component.GrossNetScope;
import vn.yourhrm.payroll.internal.domain.component.NonProratedRule;
import vn.yourhrm.payroll.internal.domain.component.PitCapPeriod;
import vn.yourhrm.payroll.internal.domain.component.PitTreatment;
import vn.yourhrm.payroll.internal.domain.component.ProrationBasis;
import vn.yourhrm.payroll.internal.domain.component.RoundingRule;
import vn.yourhrm.payroll.internal.domain.component.TreatmentFlags;
import vn.yourhrm.payroll.internal.domain.formula.PayrollCatalog;
import vn.yourhrm.payroll.internal.domain.formula.PayrollFunctions;
import vn.yourhrm.shared.expression.CompileResult;
import vn.yourhrm.shared.expression.Limits;
import vn.yourhrm.shared.expression.Yfl;
import vn.yourhrm.shared.expression.YflType;

/**
 * The calculation kernel (US-PAY-043..051, 054) on hand-computed cases. Legal values are the BRD §5 examples, all
 * {@code [verify-legal]}: the cases check the mechanics, not the law. January 2027, Monday to Friday working days
 * (21), standard days 21 unless stated.
 */
class PayrollKernelTest {

    static final LocalDate JAN1 = LocalDate.of(2027, 1, 1);
    static final LocalDate JAN31 = LocalDate.of(2027, 1, 31);

    static Map<String, Object> law() {
        Map<String, Object> m = new HashMap<>();
        m.put(PayrollLegalKeys.INSURANCE_EE_RATE, Map.of("SI", d("8"), "HI", d("1.5"), "UI", d("1")));
        m.put(PayrollLegalKeys.INSURANCE_ER_RATE, Map.of("SI", d("17"), "HI", d("3"), "UI", d("1"),
                "OA_OD", d("0.5")));
        m.put(PayrollLegalKeys.INSURANCE_REFERENCE_LEVEL, d("2340000"));
        m.put(PayrollLegalKeys.INSURANCE_CAP_MULTIPLIER, Map.of("SI", d("20"), "HI", d("20"), "UI", d("20")));
        m.put(PayrollLegalKeys.INSURANCE_EXEMPT_NONWORK_DAYS, d("14"));
        m.put(PayrollLegalKeys.PIT_BRACKETS, List.of(bracket("5000000", "5"), bracket("10000000", "10"),
                bracket("18000000", "15"), bracket("32000000", "20"), bracket("52000000", "25"),
                bracket("80000000", "30"), bracket(null, "35")));
        m.put(PayrollLegalKeys.PIT_DEDUCTION_SELF, d("11000000"));
        m.put(PayrollLegalKeys.PIT_DEDUCTION_DEPENDANT, d("4400000"));
        m.put(PayrollLegalKeys.PIT_NON_RESIDENT_RATE, d("20"));
        m.put(PayrollLegalKeys.PIT_CASUAL_RATE, d("10"));
        m.put(PayrollLegalKeys.PIT_CASUAL_THRESHOLD, d("2000000"));
        m.put(PayrollLegalKeys.OT_MIN_MULTIPLIER_PCT, Map.of("OT-WD", d("150"), "OT-RD", d("200"),
                "OT-PH", d("300")));
        m.put(PayrollLegalKeys.OT_NIGHT_PREMIUM_PCT, d("30"));
        m.put(PayrollLegalKeys.OT_NIGHT_OT_DAY_PREMIUM_PCT, d("20"));
        m.put(PayrollLegalKeys.MIN_WAGE_MONTHLY, Map.of("I", d("4960000"), "II", d("4410000")));
        m.put(PayrollLegalKeys.MIN_WAGE_HOURLY, Map.of("I", d("23800"), "II", d("21200")));
        m.put("PIT.EXEMPT.MEAL_MONTHLY", d("730000"));
        m.put(PayrollLegalKeys.INSURANCE_OA_OD_ALLOWED_PCT, List.of(d("0.5"), d("0.3")));
        m.put(PayrollLegalKeys.TRADE_UNION_ER_RATE, d("2"));
        m.put(PayrollLegalKeys.TRADE_UNION_EE_RATE, d("1"));
        m.put(PayrollLegalKeys.TRADE_UNION_EE_CAP_REFERENCE_PCT, d("10"));
        return m;
    }

    static Map<String, Object> bracket(String upTo, String rate) {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("upTo", upTo == null ? null : d(upTo));
        b.put("rate", d(rate));
        return b;
    }

    static BigDecimal d(String v) {
        return new BigDecimal(v);
    }

    /** A fluent case. */
    static final class Case {
        LocalDate hire = LocalDate.of(2020, 1, 1);
        LocalDate end;
        BigDecimal std = d("21");
        BigDecimal stdHours = d("168");
        String residency = "RESIDENT";
        String pitMethod;
        int dependants;
        boolean family = true;
        Set<String> insured = Set.of("SI", "HI", "UI", "OA_OD");
        String region = "I";
        boolean member;
        boolean kpcd;
        BigDecimal oaOd;
        CalcInput.Pit pit;
        final List<SalaryTerms> salaries = new ArrayList<>();
        final List<AttendanceLine> attendance = new ArrayList<>();
        final List<VariableInput> inputs = new ArrayList<>();
        final Map<String, ComponentDef> components = new LinkedHashMap<>();
        final Map<String, Object> law = law();
        final Map<String, BigDecimal> ot = new HashMap<>();
        final List<CalcInput.Deduction> deductions = new ArrayList<>();
        List<String> deductionOrder;
        RoundingRule netRounding;

        Case gross(String base, ContractAllowance... allowances) {
            salaries.add(new SalaryTerms(JAN1.minusYears(1), null, "GROSS", "MONTHLY", d(base), null, null, null,
                    List.of(allowances)));
            return this;
        }

        Case net(String agreedNet) {
            salaries.add(new SalaryTerms(JAN1.minusYears(1), null, "NET", "MONTHLY", d(agreedNet), d(agreedNet),
                    null, null, List.of()));
            return this;
        }

        Case att(String category, String qty) {
            attendance.add(new AttendanceLine(JAN1, JAN31, category, d(qty), false));
            return this;
        }

        Case component(ComponentDef c) {
            components.put(c.code(), c);
            return this;
        }

        CalcResult run() {
            Period p = new Period(JAN1, JAN31, std, stdHours, day -> day.getDayOfWeek() != DayOfWeek.SATURDAY
                    && day.getDayOfWeek() != DayOfWeek.SUNDAY, List.of());
            Employee e = new Employee(hire, end, residency, pitMethod, dependants, family, insured, region, Map.of(),
                    member, kpcd, oaOd);
            return PayrollKernel.calculate(new CalcInput(p, e, salaries, attendance, inputs, components,
                    (key, asOf) -> Optional.ofNullable(law.get(key)), null,
                    new Settings(ot, deductionOrder, netRounding), pit, deductions));
        }
    }

    static ComponentDef allowance(String code, TreatmentFlags flags) {
        return new ComponentDef(code, code, ComponentType.ALLOWANCE, CalcMethod.FIXED, null, null, flags,
                RoundingRule.DEFAULT, 10, true, false);
    }

    static TreatmentFlags flags(boolean prorated, NonProratedRule rule, boolean leavePay, boolean otRate,
            TreatmentFlags.Pit pit) {
        return new TreatmentFlags(pit, new TreatmentFlags.Bases(false, false, false, leavePay, false, otRate),
                new TreatmentFlags.Proration(prorated, ProrationBasis.STD_DAYS, rule, d("15")),
                new TreatmentFlags.GrossNet(GrossNetScope.BOTH, false));
    }

    static final TreatmentFlags.Pit TAXABLE = new TreatmentFlags.Pit(PitTreatment.TAXABLE, null, null, null);

    static BigDecimal amount(CalcResult r, String code) {
        return r.lines().stream().filter(l -> l.code().equals(code)).map(Line::amount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    static boolean has(CalcResult r, String exception) {
        return r.exceptions().stream().anyMatch(x -> x.code().equals(exception));
    }

    // -------------------------------------------------------------------------------------------- GROSS

    @Test
    void fullMonthGrossToNet() {
        CalcResult r = new Case().gross("20000000").run();
        assertThat(amount(r, KernelCodes.BASE_SALARY)).isEqualByComparingTo("20000000");
        assertThat(amount(r, "SI_EE")).isEqualByComparingTo("1600000");
        assertThat(amount(r, "HI_EE")).isEqualByComparingTo("300000");
        assertThat(amount(r, "UI_EE")).isEqualByComparingTo("200000");
        assertThat(amount(r, "SI_ER")).isEqualByComparingTo("3400000");
        assertThat(amount(r, KernelCodes.OA_OD_ER)).isEqualByComparingTo("100000");
        // assessable 20,000,000 - 2,100,000 - 11,000,000 = 6,900,000: 5,000,000 x 5% + 1,900,000 x 10%
        assertThat(r.totals().assessable()).isEqualByComparingTo("6900000");
        assertThat(r.totals().pit()).isEqualByComparingTo("440000");
        assertThat(r.totals().net()).isEqualByComparingTo("17460000");
        assertThat(amount(r, KernelCodes.NET_PAY)).isEqualByComparingTo("17460000");
        assertThat(r.segments()).hasSize(1);
        assertThat(r.exceptions()).isEmpty();
    }

    @Test
    void netPayIsRoundedWithTheDifferenceAsALine() {
        CalcResult plain = new Case().gross("20000777").run();
        BigDecimal unrounded = plain.totals().net();
        assertThat(unrounded.remainder(d("1000")).signum()).isNotZero();
        assertThat(plain.lines()).noneMatch(l -> l.code().equals(KernelCodes.NET_ROUNDING));

        for (String mode : List.of("HALF_UP", "DOWN", "UP")) {
            Case c = new Case().gross("20000777");
            c.netRounding = RoundingRule.of(mode, d("1000"));
            CalcResult r = c.run();
            BigDecimal paid = c.netRounding.apply(unrounded);
            assertThat(r.totals().net()).isEqualByComparingTo(paid);
            assertThat(amount(r, KernelCodes.NET_PAY)).isEqualByComparingTo(paid);
            assertThat(amount(r, KernelCodes.NET_ROUNDING)).isEqualByComparingTo(paid.subtract(unrounded));
            assertThat(r.lines()).filteredOn(l -> l.code().equals(KernelCodes.NET_PAY)).singleElement()
                    .satisfies(l -> assertThat(l.amountUnrounded()).isEqualByComparingTo(unrounded));
            // gross, insurance and PIT are untouched
            assertThat(r.totals().pit()).isEqualByComparingTo(plain.totals().pit());
            assertThat(r.totals().gross()).isEqualByComparingTo(plain.totals().gross());
        }
        assertThat(new Case().gross("20000777").run().totals().net().remainder(d("1000")).signum()).isNotZero();
    }

    @Test
    void insuranceIsCappedAndDependantsReduceTheTax() {
        Case c = new Case().gross("60000000");
        c.dependants = 2;
        CalcResult r = c.run();
        // SI/HI on 20 x 2,340,000 = 46,800,000; UI on 60,000,000 (cap 20 x 4,960,000 = 99,200,000)
        assertThat(amount(r, "SI_EE")).isEqualByComparingTo("3744000");
        assertThat(amount(r, "HI_EE")).isEqualByComparingTo("702000");
        assertThat(amount(r, "UI_EE")).isEqualByComparingTo("600000");
        BigDecimal assessable = d("60000000").subtract(d("5046000")).subtract(d("11000000"))
                .subtract(d("8800000"));
        assertThat(r.totals().assessable()).isEqualByComparingTo(assessable);
        assertThat(r.totals().familyDeduction()).isEqualByComparingTo("19800000");
    }

    @Test
    void midMonthJoinerIsProratedOverTheLegalEntitysWorkingDays() {
        Case c = new Case().gross("21000000");
        c.hire = LocalDate.of(2027, 1, 18); // 10 of the 21 working days
        CalcResult r = c.run();
        assertThat(amount(r, KernelCodes.BASE_SALARY)).isEqualByComparingTo("10000000");
        assertThat(r.segments().getFirst().reasons()).containsExactly("HIRE");
        // 11 working days before the hire < 14: SI is due on the full declared salary (BR-PAY-042)
        assertThat(amount(r, "SI_EE")).isEqualByComparingTo("1680000");

        Case late = new Case().gross("21000000");
        late.hire = LocalDate.of(2027, 1, 25); // 16 working days not employed >= 14: no SI / HI / UI
        CalcResult r2 = late.run();
        assertThat(r2.totals().employeeInsurance()).isZero();
        assertThat(has(r2, "insurance-exempt-nonwork-days")).isTrue();
    }

    @Test
    void aSalaryChangeMidPeriodSplitsTheSegments() {
        Case c = new Case();
        c.salaries.add(new SalaryTerms(JAN1.minusYears(1), LocalDate.of(2027, 1, 16), "GROSS", "MONTHLY",
                d("21000000"), null, null, null, List.of()));
        c.salaries.add(new SalaryTerms(LocalDate.of(2027, 1, 16), null, "GROSS", "MONTHLY", d("31500000"), null,
                null, null, List.of()));
        CalcResult r = c.run();
        assertThat(r.segments()).hasSize(2);
        assertThat(r.segments().get(1).reasons()).containsExactly("SALARY");
        // 1-15 Jan: 11 working days x 1,000,000; 16-31 Jan: 10 x 1,500,000
        List<Line> base = r.lines().stream().filter(l -> l.code().equals(KernelCodes.BASE_SALARY)).toList();
        assertThat(base).extracting(Line::amount).usingElementComparator(BigDecimal::compareTo)
                .containsExactly(d("11000000"), d("15000000"));
        // SI on the declared salary of the last segment
        assertThat(amount(r, "SI_EE")).isEqualByComparingTo("2520000");
    }

    @Test
    void timesheetDaysDecideBaseLeaveUnpaidAndSiLeave() {
        Case c = new Case().gross("22000000", new ContractAllowance("ALW_PHONE", d("1100000"), false),
                new ContractAllowance("ALW_RESP", d("2200000"), false));
        c.std = d("22");
        c.component(allowance("ALW_PHONE", flags(true, null, false, false, TAXABLE)));
        c.component(allowance("ALW_RESP", flags(true, null, true, false, TAXABLE)));
        c.att("WORKED_DAYS", "18").att("PAID_LEAVE_DAYS.ANNUAL", "2").att("UNPAID_DAYS.PERSONAL", "1")
                .att("SI_LEAVE_DAYS.SICK", "1");
        CalcResult r = c.run();
        assertThat(amount(r, KernelCodes.BASE_SALARY)).isEqualByComparingTo("18000000");
        // leave pay at base + leave-pay-basis components: (22,000,000 + 2,200,000) / 22 x 2
        assertThat(amount(r, KernelCodes.LEAVE_PAY)).isEqualByComparingTo("2200000");
        assertThat(amount(r, KernelCodes.UNPAID_DEDUCTION)).isEqualByComparingTo("1000000");
        // allowances prorated over the days worked
        assertThat(amount(r, "ALW_PHONE")).isEqualByComparingTo("900000");
        assertThat(amount(r, "ALW_RESP")).isEqualByComparingTo("1800000");
        assertThat(r.segments().getFirst().siLeaveDays()).isEqualByComparingTo("1");
        assertThat(r.totals().gross()).isEqualByComparingTo("22900000");
    }

    @Test
    void overtimeAtTheLegalFloorOrTheCompanyMultiplierWithTheExemptPremium() {
        Case c = new Case().gross("16800000"); // hourly 100,000 (168 standard hours)
        c.att("WORKED_DAYS", "21").att("OT_HOURS.OT-WD", "10").att("OT_HOURS.OT-RD-N", "4")
                .att("NIGHT_HOURS", "8");
        CalcResult r = c.run();
        Line wd = r.lines().stream().filter(l -> "OT-WD".equals(l.detail())).findFirst().orElseThrow();
        assertThat(wd.amount()).isEqualByComparingTo("1500000");
        assertThat(wd.taxable()).isEqualByComparingTo("1000000");
        assertThat(wd.exempt()).isEqualByComparingTo("500000");
        Line rdn = r.lines().stream().filter(l -> "OT-RD-N".equals(l.detail())).findFirst().orElseThrow();
        // ND 145/2020 art. 57: (200% + 30% + 20% x 200%) x 4 h (the 20% is on the rest-day pay)
        assertThat(rdn.amount()).isEqualByComparingTo("1080000");
        assertThat(rdn.exempt()).isEqualByComparingTo("680000");
        assertThat(amount(r, KernelCodes.NIGHT_PAY)).isEqualByComparingTo("240000");
        assertThat(r.totals().taxableIncome()).isEqualByComparingTo(d("16800000").add(d("1400000")));

        // weekday night OT: 150% + 30% + 20% x 100% without day OT before, 20% x 150% after day OT
        Case wdn = new Case().gross("16800000");
        wdn.att("WORKED_DAYS", "21").att("OT_HOURS.OT-WD-N", "4");
        wdn.attendance.add(new AttendanceLine(JAN1, JAN31, "OT_HOURS.OT-WD-N", d("2"), true));
        Line n = wdn.run().lines().stream().filter(l -> "OT-WD-N".equals(l.detail())).findFirst().orElseThrow();
        assertThat(n.amount()).isEqualByComparingTo("1220000"); // 4 h x 200% + 2 h x 210%

        Case company = new Case().gross("16800000");
        company.att("WORKED_DAYS", "21").att("OT_HOURS.OT-WD", "10");
        company.ot.put("OT-WD", d("160"));
        assertThat(amount(company.run(), KernelCodes.OT_PAY)).isEqualByComparingTo("1600000");
        Case below = new Case().gross("16800000");
        below.att("WORKED_DAYS", "21").att("OT_HOURS.OT-WD", "10");
        below.ot.put("OT-WD", d("120"));
        CalcResult b = below.run();
        assertThat(amount(b, KernelCodes.OT_PAY)).isEqualByComparingTo("1500000");
        assertThat(has(b, "ot-multiplier-below-floor")).isTrue();
    }

    @Test
    void otRateBasisIncludesFlaggedAllowances() {
        Case c = new Case().gross("15120000", new ContractAllowance("ALW_SKILL", d("1680000"), false));
        c.component(allowance("ALW_SKILL", flags(false, NonProratedRule.FULL, false, true, TAXABLE)));
        c.att("WORKED_DAYS", "21").att("OT_HOURS.OT-WD", "1");
        assertThat(amount(c.run(), KernelCodes.OT_PAY)).isEqualByComparingTo("150000");
    }

    @Test
    void nonProratedRulesForAPartialMonth() {
        TreatmentFlags full = flags(false, NonProratedRule.FULL, false, false, TAXABLE);
        TreatmentFlags none = flags(false, NonProratedRule.NONE, false, false, TAXABLE);
        TreatmentFlags threshold = flags(false, NonProratedRule.THRESHOLD, false, false, TAXABLE);
        Case c = new Case().gross("21000000", new ContractAllowance("A_FULL", d("500000"), false),
                new ContractAllowance("A_NONE", d("500000"), false),
                new ContractAllowance("A_THR", d("500000"), false));
        c.component(allowance("A_FULL", full)).component(allowance("A_NONE", none))
                .component(allowance("A_THR", threshold));
        c.hire = LocalDate.of(2027, 1, 18); // 10 paid days < threshold 15
        CalcResult r = c.run();
        assertThat(amount(r, "A_FULL")).isEqualByComparingTo("500000");
        assertThat(amount(r, "A_NONE")).isZero();
        assertThat(amount(r, "A_THR")).isZero();
    }

    @Test
    void partlyExemptAllowanceIsTaxedAboveItsCap() {
        TreatmentFlags meal = flags(false, NonProratedRule.FULL, false, false,
                new TreatmentFlags.Pit(PitTreatment.PARTIAL_EXEMPT, "PIT.EXEMPT.MEAL_MONTHLY", null,
                        PitCapPeriod.MONTH));
        Case c = new Case().gross("20000000", new ContractAllowance("ALW_LUNCH", d("1000000"), false));
        c.component(allowance("ALW_LUNCH", meal));
        CalcResult r = c.run();
        Line lunch = r.lines().stream().filter(l -> l.code().equals("ALW_LUNCH")).findFirst().orElseThrow();
        assertThat(lunch.exempt()).isEqualByComparingTo("730000");
        assertThat(lunch.taxable()).isEqualByComparingTo("270000");
        assertThat(r.totals().taxableIncome()).isEqualByComparingTo("20270000");
    }

    @Test
    void variableInputsAndDeductions() {
        Case c = new Case().gross("20000000");
        c.component(new ComponentDef("BONUS", "Thưởng", ComponentType.EARNING, CalcMethod.MANUAL, null, null,
                flags(false, NonProratedRule.FULL, false, false, TAXABLE), RoundingRule.DEFAULT, 20, false, false));
        c.component(new ComponentDef("DED_UNION", "Khấu trừ", ComponentType.DEDUCTION, CalcMethod.MANUAL, null,
                null, flags(false, NonProratedRule.FULL, false, false, TAXABLE), RoundingRule.DEFAULT, 90, false,
                false));
        c.inputs.add(new VariableInput("BONUS", d("5000000"), null));
        c.inputs.add(new VariableInput("DED_UNION", d("100000"), LocalDate.of(2027, 1, 10)));
        CalcResult r = c.run();
        assertThat(amount(r, "BONUS")).isEqualByComparingTo("5000000");
        assertThat(r.totals().deductions()).isEqualByComparingTo("100000");
        assertThat(r.totals().gross()).isEqualByComparingTo("25000000");
        assertThat(r.totals().net()).isEqualByComparingTo(r.totals().gross().subtract(r.totals().employeeInsurance())
                .subtract(r.totals().pit()).subtract(d("100000")));
    }

    @Test
    void dailyAndHourlySalariesAreRatesPerStandardDayAndHour() {
        Case daily = new Case();
        daily.salaries.add(new SalaryTerms(JAN1.minusYears(1), null, "GROSS", "DAILY", d("300000"), null, null, null,
                List.of()));
        daily.att("WORKED_DAYS", "20").att("UNPAID_DAYS.PERSONAL", "1");
        CalcResult rd = daily.run();
        assertThat(amount(rd, KernelCodes.BASE_SALARY)).isEqualByComparingTo("6000000"); // 300,000 x 20
        assertThat(amount(rd, "SI_EE")).isEqualByComparingTo("504000"); // 300,000 x 21 x 8%
        Case hourly = new Case();
        hourly.salaries.add(new SalaryTerms(JAN1.minusYears(1), null, "GROSS", "HOURLY", d("25000"), null, null,
                null, List.of()));
        CalcResult rh = hourly.run();
        assertThat(amount(rh, KernelCodes.BASE_SALARY)).isEqualByComparingTo("4200000"); // 25,000 x 168
        assertThat(has(rh, "below-minimum-wage")).isFalse();
    }

    @Test
    void formulaComponentsRunInDependencyOrder() {
        PayrollCatalog cat = new PayrollCatalog(Set.of("BASE_SALARY", "KPI", "KPI_TOP"), Map.of(), Set.of(),
                Set.of("WORKED_DAYS"), k -> Optional.empty());
        Case c = new Case().gross("20000000");
        c.component(formula("KPI_TOP", "ELEMENT(\"KPI\") * 2", cat, 1));
        c.component(formula("KPI", "ELEMENT(\"BASE_SALARY\") * 0.1", cat, 5));
        CalcResult r = c.run();
        assertThat(amount(r, "KPI")).isEqualByComparingTo("2000000");
        assertThat(amount(r, "KPI_TOP")).isEqualByComparingTo("4000000");
    }

    static ComponentDef formula(String code, String expression, PayrollCatalog cat, int order) {
        CompileResult cr = Yfl.compile(expression, PayrollFunctions.SET, cat, YflType.DECIMAL, Yfl.LANGUAGE_VERSION, Limits.DEFAULT);
        assertThat(cr.errors()).isEmpty();
        return new ComponentDef(code, code, ComponentType.EARNING, CalcMethod.FORMULA, null, cr.formula(),
                flags(false, NonProratedRule.FULL, false, false, TAXABLE), RoundingRule.DEFAULT, order, false, true);
    }

    @Test
    void nonResidentsPayAFlatRateWithoutDeductions() {
        Case c = new Case().gross("30000000");
        c.residency = "NON_RESIDENT";
        c.insured = Set.of();
        CalcResult r = c.run();
        assertThat(r.totals().pit()).isEqualByComparingTo("6000000");
        assertThat(r.totals().net()).isEqualByComparingTo("24000000");
        assertThat(r.lines().stream().filter(l -> l.code().equals(KernelCodes.PIT)).findFirst().orElseThrow()
                .detail()).isEqualTo("FLAT_20");
    }

    @Test
    void belowTheRegionalMinimumWageIsAnException() {
        CalcResult r = new Case().gross("4000000").run();
        assertThat(r.exceptions()).anySatisfy(x -> {
            assertThat(x.code()).isEqualTo("below-minimum-wage");
            assertThat(x.severity()).isEqualTo("ERROR");
        });
        assertThat(amount(r, KernelCodes.BASE_SALARY)).isEqualByComparingTo("4000000"); // never corrected
    }

    // -------------------------------------------------------------------------------------------- NET

    @Test
    void netIsGrossedUpToTheSmallestBaseReachingTheAgreedNet() {
        CalcResult r = new Case().net("17460000").run();
        assertThat(r.grossedUp().base()).isEqualByComparingTo("20000000");
        assertThat(r.grossedUp().iterations()).isLessThanOrEqualTo(PayrollKernel.MAX_ITERATIONS);
        assertThat(r.totals().net()).isEqualByComparingTo("17460000");
        assertThat(r.grossedUp().employerPit()).isEqualByComparingTo("440000");
        assertThat(amount(r, KernelCodes.PIT_EMPLOYER_BORNE)).isEqualByComparingTo("440000");
    }

    @Test
    void grossUpConvergesAtCapsAndBracketEdgesWithinOneDong() {
        for (String target : List.of("5000000", "9876543", "35000000", "54321000", "120000000")) {
            Case c = new Case().net(target);
            c.dependants = 1;
            CalcResult r = c.run();
            assertThat(r.totals().net()).as(target).isGreaterThanOrEqualTo(d(target));
            assertThat(r.totals().net().subtract(d(target))).as(target).isLessThanOrEqualTo(BigDecimal.ONE);
        }
    }

    @Test
    void overtimeOfANetEmployeeIsGrossAndTaxedOnTop() {
        Case c = new Case().net("17460000");
        c.att("WORKED_DAYS", "21").att("OT_HOURS.OT-WD", "8");
        CalcResult r = c.run();
        assertThat(r.grossedUp().base()).isEqualByComparingTo("20000000");
        BigDecimal ot = amount(r, KernelCodes.OT_PAY);
        assertThat(ot).isPositive();
        // the OT premium is exempt; its normal part is taxed at the marginal 10% on top of the agreed net
        assertThat(r.totals().net()).isLessThan(d("17460000").add(ot));
        assertThat(r.totals().net()).isGreaterThan(d("17460000"));
    }

    @Test
    void missingLegalParameterIsAnError() {
        Case c = new Case().gross("20000000");
        c.law.remove(PayrollLegalKeys.PIT_BRACKETS);
        assertThatThrownBy(c::run).isInstanceOf(CalcError.class).extracting("code")
                .isEqualTo("legal-parameter-missing");
    }

    @Test
    void notEmployedInThePeriod() {
        Case c = new Case().gross("20000000");
        c.hire = LocalDate.of(2027, 2, 1);
        CalcResult r = c.run();
        assertThat(r.lines()).isEmpty();
        assertThat(has(r, "not-employed-in-period")).isTrue();
    }

    // -------------------------------------------------------------------------------------------- §4.3

    static CalcResult.Contribution contribution(CalcResult r, String type) {
        return r.contributions().stream().filter(c -> c.type().equals(type)).findFirst().orElseThrow();
    }

    @Test
    void declaredSiSalaryFloorAndCapsPerType() {
        Case declared = new Case();
        declared.salaries.add(new SalaryTerms(JAN1.minusYears(1), null, "GROSS", "MONTHLY", d("20000000"), null,
                d("10000000"), null, List.of()));
        CalcResult r = declared.run();
        assertThat(contribution(r, "SI").basis()).isEqualByComparingTo("10000000");
        assertThat(amount(r, "SI_EE")).isEqualByComparingTo("800000");

        // no declared amount: base + allowances in the SI salary or flagged is_si_basis
        TreatmentFlags si = new TreatmentFlags(TAXABLE, new TreatmentFlags.Bases(true, false, false, false, false,
                false), new TreatmentFlags.Proration(false, null, NonProratedRule.FULL, null),
                new TreatmentFlags.GrossNet(GrossNetScope.BOTH, false));
        Case flagged = new Case().gross("10000000", new ContractAllowance("ALW_RESP", d("1000000"), false),
                new ContractAllowance("ALW_TOXIC", d("500000"), true),
                new ContractAllowance("ALW_PHONE", d("300000"), false));
        flagged.component(allowance("ALW_RESP", si));
        assertThat(contribution(flagged.run(), "SI").basis()).isEqualByComparingTo("11500000");

        // below the regional minimum: the minimum is declared
        Case low = new Case();
        low.salaries.add(new SalaryTerms(JAN1.minusYears(1), null, "GROSS", "MONTHLY", d("6000000"), null,
                d("3000000"), null, List.of()));
        CalcResult rl = low.run();
        assertThat(contribution(rl, "SI").basis()).isEqualByComparingTo("4960000");
        assertThat(has(rl, "si-basis-raised-to-minimum")).isTrue();

        // UI capped at 20 x the regional minimum, SI / HI at 20 x the reference level
        CalcResult high = new Case().gross("120000000").run();
        assertThat(contribution(high, "UI").basis()).isEqualByComparingTo("99200000");
        assertThat(contribution(high, "UI").cap()).isEqualByComparingTo("99200000");
        assertThat(contribution(high, "HI").basis()).isEqualByComparingTo("46800000");
    }

    @Test
    void monthStatusesMaternityNonWorkAndNotParticipating() {
        Case maternity = new Case().gross("20000000");
        maternity.att("WORKED_DAYS", "0").att("SI_LEAVE_DAYS.MATERNITY", "21");
        CalcResult m = maternity.run();
        assertThat(contribution(m, "SI").status()).isEqualTo("EXEMPT");
        assertThat(contribution(m, "SI").reason()).isEqualTo("MATERNITY");
        assertThat(m.totals().employeeInsurance()).isZero();
        assertThat(m.totals().employerInsurance()).isZero();

        Case unpaid = new Case().gross("20000000");
        unpaid.att("WORKED_DAYS", "6").att("UNPAID_DAYS.PERSONAL", "15").att("SI_NONWORK_DAYS", "15");
        CalcResult u = unpaid.run();
        assertThat(contribution(u, "HI").status()).isEqualTo("NO_CONTRIBUTION");
        assertThat(contribution(u, "HI").reason()).isEqualTo("NONWORK_DAYS");
        assertThat(u.totals().employeeInsurance()).isZero();

        Case foreigner = new Case().gross("20000000");
        foreigner.insured = Set.of("SI", "HI", "OA_OD");
        CalcResult f = foreigner.run();
        assertThat(contribution(f, "UI").status()).isEqualTo("NOT_PARTICIPATING");
        assertThat(amount(f, "UI_EE")).isZero();
        assertThat(contribution(f, "SI").status()).isEqualTo("CONTRIBUTE");
    }

    @Test
    void oaOdRateFromTheLegalEntityDecisionWhenThePackAllowsIt() {
        Case reduced = new Case().gross("20000000");
        reduced.oaOd = d("0.3");
        assertThat(amount(reduced.run(), KernelCodes.OA_OD_ER)).isEqualByComparingTo("60000");
        Case wrong = new Case().gross("20000000");
        wrong.oaOd = d("0.2");
        CalcResult r = wrong.run();
        assertThat(amount(r, KernelCodes.OA_OD_ER)).isEqualByComparingTo("100000");
        assertThat(has(r, "oa-od-rate-not-allowed")).isTrue();
    }

    @Test
    void tradeUnionFundAndCappedDuesOfMembers() {
        Case c = new Case().gross("20000000");
        c.kpcd = true;
        c.member = true;
        CalcResult r = c.run();
        assertThat(amount(r, KernelCodes.TU_ER)).isEqualByComparingTo("400000");
        assertThat(amount(r, KernelCodes.TU_EE)).isEqualByComparingTo("200000");
        assertThat(r.totals().pit()).isEqualByComparingTo("440000"); // dues are not deductible from taxable income
        assertThat(r.totals().net()).isEqualByComparingTo("17260000");
        assertThat(contribution(r, "TU").employee()).isEqualByComparingTo("200000");

        Case high = new Case().gross("60000000");
        high.member = true;
        CalcResult h = high.run();
        assertThat(amount(h, KernelCodes.TU_EE)).isEqualByComparingTo("234000"); // 10% of 2,340,000
        assertThat(amount(h, KernelCodes.TU_ER)).isZero();

        Case none = new Case().gross("20000000");
        assertThat(none.run().contributions()).extracting(CalcResult.Contribution::type).doesNotContain("TU");
    }

    @Test
    void netEmployeesPayTheirOwnDuesOnTopOfTheGrossUp() {
        Case c = new Case().net("17460000");
        c.member = true;
        CalcResult r = c.run();
        assertThat(r.grossedUp().base()).isEqualByComparingTo("20000000");
        assertThat(r.totals().net()).isEqualByComparingTo("17260000");
    }
}
