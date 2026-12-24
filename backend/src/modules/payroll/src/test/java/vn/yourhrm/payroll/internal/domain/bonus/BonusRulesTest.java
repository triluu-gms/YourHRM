package vn.yourhrm.payroll.internal.domain.bonus;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import vn.yourhrm.payroll.internal.domain.bonus.BonusRules.Facts;
import vn.yourhrm.payroll.internal.domain.bonus.BonusRules.Result;
import vn.yourhrm.payroll.internal.domain.bonus.BonusRules.Rule;
import vn.yourhrm.payroll.internal.domain.bonus.BonusRules.Salary;

class BonusRulesTest {

    static final LocalDate DEC31 = LocalDate.of(2027, 12, 31);

    static Rule rule(String basis, String leaver, String proration, int minService, boolean settlement) {
        return new Rule(BonusRules.THIRTEENTH_MONTH, basis, new BigDecimal("6000000"), BigDecimal.ONE, minService,
                Set.of("INTERN"), Set.of("SEASONAL"), leaver, proration, 15, 1000, settlement);
    }

    static Facts facts(LocalDate hire, LocalDate last, String category, String contract, Salary... salaries) {
        return new Facts(UUID.randomUUID(), hire, last, category, contract, List.of(salaries));
    }

    static Salary salary(String from, String to, String base) {
        return new Salary(LocalDate.parse(from), to == null ? null : LocalDate.parse(to), new BigDecimal(base));
    }

    @Test
    void aFullYearEmployeeGetsOneMonthOfTheBaseSalaryAtTheReferenceDate() {
        Result r = BonusRules.evaluate(rule("BASE_SALARY", "EXCLUDED", "MONTHS_WORKED", 3, false),
                facts(LocalDate.of(2020, 3, 1), null, "EMPLOYEE", "INDEFINITE",
                        salary("2020-03-01", "2027-07-01", "18000000"), salary("2027-07-01", null, "20000000")),
                2027, DEC31);
        assertThat(r.eligible()).isTrue();
        assertThat(r.reason()).isEqualTo("ELIGIBLE");
        assertThat(r.workedUnits()).isEqualByComparingTo("12");
        assertThat(r.factor()).isEqualByComparingTo("1");
        assertThat(r.amount()).isEqualByComparingTo("20000000");
    }

    @Test
    void aJoinerIsProratedByTheMonthsWithEnoughDaysAndTheAverageSalaryUsesTheMonthsEmployed() {
        // hired 10 April: April counts (21 days >= 15), 9 months; average of 3 x 12m and 6 x 15m = 14m
        Result r = BonusRules.evaluate(rule("AVERAGE_BASE_SALARY", "EXCLUDED", "MONTHS_WORKED", 0, false),
                facts(LocalDate.of(2027, 4, 10), null, "EMPLOYEE", null,
                        salary("2027-04-10", "2027-07-01", "12000000"), salary("2027-07-01", null, "15000000")),
                2027, DEC31);
        assertThat(r.reason()).isEqualTo("PRORATED");
        assertThat(r.workedUnits()).isEqualByComparingTo("9");
        assertThat(r.factor()).isEqualByComparingTo("0.75");
        assertThat(r.basis()).isEqualByComparingTo("14000000");
        assertThat(r.amount()).isEqualByComparingTo("10500000");
        // hired 20 April: April has 11 days, not counted
        Result late = BonusRules.evaluate(rule("FIXED_AMOUNT", "EXCLUDED", "MONTHS_WORKED", 0, false),
                facts(LocalDate.of(2027, 4, 20), null, null, null), 2027, DEC31);
        assertThat(late.workedUnits()).isEqualByComparingTo("8");
        assertThat(late.amount()).isEqualByComparingTo("4000000");
    }

    @Test
    void daysWorkedProrationAndRounding() {
        Result r = BonusRules.evaluate(rule("FIXED_AMOUNT", "EXCLUDED", "DAYS_WORKED", 0, false),
                facts(LocalDate.of(2027, 7, 1), null, null, null), 2027, DEC31);
        // 184 / 365 x 6,000,000 = 3,024,657.5 -> 3,025,000
        assertThat(r.workedUnits()).isEqualByComparingTo("184");
        assertThat(r.amount()).isEqualByComparingTo("3025000");
    }

    @Test
    void exclusionsLeaversAndShortService() {
        Rule rule = rule("FIXED_AMOUNT", "EXCLUDED", "NONE", 6, false);
        assertThat(BonusRules.evaluate(rule, facts(LocalDate.of(2020, 1, 1), null, "INTERN", null), 2027, DEC31)
                .reason()).isEqualTo("EXCLUDED_CATEGORY");
        assertThat(BonusRules.evaluate(rule, facts(LocalDate.of(2020, 1, 1), null, null, "SEASONAL"), 2027, DEC31)
                .reason()).isEqualTo("EXCLUDED_CONTRACT");
        assertThat(BonusRules.evaluate(rule, facts(LocalDate.of(2020, 1, 1), LocalDate.of(2027, 9, 30), null, null),
                2027, DEC31).reason()).isEqualTo("LEAVER");
        assertThat(BonusRules.evaluate(rule, facts(LocalDate.of(2027, 8, 1), null, null, null), 2027, DEC31)
                .reason()).isEqualTo("SERVICE_TOO_SHORT");
        assertThat(BonusRules.evaluate(rule, facts(LocalDate.of(2028, 2, 1), null, null, null), 2027, DEC31)
                .reason()).isEqualTo("NOT_EMPLOYED");
        Result noSalary = BonusRules.evaluate(rule("BASE_SALARY", "EXCLUDED", "NONE", 0, false),
                facts(LocalDate.of(2020, 1, 1), null, null, null), 2027, DEC31);
        assertThat(noSalary.eligible()).isFalse();
        assertThat(noSalary.reason()).isEqualTo("NO_BASIS");
        // NONE proration: full amount even when hired mid-year
        assertThat(BonusRules.evaluate(rule("FIXED_AMOUNT", "EXCLUDED", "NONE", 0, false),
                facts(LocalDate.of(2027, 10, 1), null, null, null), 2027, DEC31).amount())
                .isEqualByComparingTo("6000000");
    }

    @Test
    void aProratedLeaverAndTheFinalSettlementPayTheMonthsWorked() {
        Rule prorated = rule("BASE_SALARY", "PRORATED", "NONE", 0, true);
        Facts leaver = facts(LocalDate.of(2020, 1, 1), LocalDate.of(2027, 9, 20), null, null,
                salary("2020-01-01", null, "24000000"));
        Result r = BonusRules.evaluate(prorated, leaver, 2027, DEC31);
        assertThat(r.reason()).isEqualTo("PRORATED");
        assertThat(r.workedUnits()).isEqualByComparingTo("9");
        assertThat(r.amount()).isEqualByComparingTo("18000000");

        Facts active = facts(LocalDate.of(2020, 1, 1), null, null, null, salary("2020-01-01", null, "24000000"));
        Result s = BonusRules.settlement(rule("BASE_SALARY", "EXCLUDED", "MONTHS_WORKED", 0, true), active,
                LocalDate.of(2027, 5, 10));
        assertThat(s.eligible()).isTrue();
        assertThat(s.workedUnits()).isEqualByComparingTo("4");
        assertThat(s.amount()).isEqualByComparingTo("8000000");
        assertThat(BonusRules.settlement(rule("BASE_SALARY", "EXCLUDED", "MONTHS_WORKED", 0, false), active,
                LocalDate.of(2027, 5, 10))).isNull();
    }

    @Test
    void monthsWorkedCapsTheMinimumAtTheMonthLength() {
        assertThat(BonusRules.monthsWorked(LocalDate.of(2027, 2, 1), LocalDate.of(2027, 2, 28), 31)).isEqualTo(1);
        assertThat(BonusRules.monthsWorked(LocalDate.of(2027, 1, 17), LocalDate.of(2027, 3, 14), 15)).isEqualTo(2);
    }
}
