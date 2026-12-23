package vn.yourhrm.people.internal.domain.expense;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import vn.yourhrm.people.internal.domain.expense.ExpenseRules.Check;
import vn.yourhrm.people.internal.domain.expense.ExpenseRules.Limit;
import vn.yourhrm.people.internal.domain.expense.ExpenseRules.Settlement;

class ExpenseRulesTest {

    static final LocalDate D = LocalDate.of(2027, 3, 10);
    static final UUID LE = UUID.randomUUID();
    static final UUID GRADE = UUID.randomUUID();

    static Limit limit(UUID le, UUID grade, String scope, String basis, String amount, String enforcement) {
        return new Limit(UUID.randomUUID(), le, grade, scope, basis, new BigDecimal(amount), enforcement,
                LocalDate.of(2027, 1, 1), null);
    }

    @Test
    void tripDaysCountHalfDays() {
        assertThat(ExpenseRules.tripDays(D, D.plusDays(2), "FULL", "FULL")).isEqualByComparingTo("3");
        assertThat(ExpenseRules.tripDays(D, D.plusDays(2), "PM", "AM")).isEqualByComparingTo("2");
        assertThat(ExpenseRules.tripDays(D, D, "AM", "AM")).isEqualByComparingTo("0.5");
        assertThat(ExpenseRules.tripDays(D, D, "FULL", "FULL")).isEqualByComparingTo("1");
    }

    @Test
    void theMostSpecificValidLimitApplies() {
        Limit any = limit(null, null, "ANY", "PER_DAY", "300000", "WARN");
        Limit le = limit(LE, null, "ANY", "PER_DAY", "400000", "WARN");
        Limit leGradeOverseas = limit(LE, GRADE, "OVERSEAS", "PER_DAY", "1000000", "WARN");
        Limit expired = new Limit(UUID.randomUUID(), LE, GRADE, "DOMESTIC", "PER_DAY", BigDecimal.TEN, "WARN",
                LocalDate.of(2026, 1, 1), LocalDate.of(2027, 1, 1));
        List<Limit> all = List.of(any, le, leGradeOverseas, expired);
        assertThat(ExpenseRules.applicable(all, D, LE, GRADE, true)).contains(leGradeOverseas);
        assertThat(ExpenseRules.applicable(all, D, LE, GRADE, false)).contains(le);
        assertThat(ExpenseRules.applicable(all, D, UUID.randomUUID(), null, null)).contains(any);
        assertThat(ExpenseRules.applicable(List.of(expired), D, LE, GRADE, false)).isEmpty();
    }

    @Test
    void limitBases() {
        Check perDay = ExpenseRules.check(limit(null, null, "ANY", "PER_DAY", "300000", "WARN"),
                new BigDecimal("1000000"), new BigDecimal("3"), null, "VND");
        assertThat(perDay.allowed()).isEqualByComparingTo("900000");
        assertThat(perDay.over()).isEqualByComparingTo("100000");
        assertThat(perDay.overLimit()).isTrue();
        assertThat(perDay.blocking()).isFalse();
        Check perTrip = ExpenseRules.check(limit(null, null, "ANY", "PER_TRIP", "2000000", "BLOCK"),
                new BigDecimal("600000"), BigDecimal.ONE, new BigDecimal("1500000"), "VND");
        assertThat(perTrip.allowed()).isEqualByComparingTo("500000");
        assertThat(perTrip.blocking()).isTrue();
        Check none = ExpenseRules.check(null, new BigDecimal("5"), BigDecimal.ONE, null, "VND");
        assertThat(none.overLimit()).isFalse();
        assertThat(none.allowed()).isNull();
    }

    @Test
    void settlementOffsetsTheAdvanceLineByLine() {
        List<BigDecimal> lines = List.of(new BigDecimal("3000000"), new BigDecimal("1500000"));
        Settlement s = ExpenseRules.settle(lines, new BigDecimal("4000000"), "VND");
        assertThat(s.offset()).isEqualByComparingTo("4000000");
        assertThat(s.payable()).isEqualByComparingTo("500000");
        assertThat(s.receivable()).isZero();
        assertThat(s.lines().get(0).reimbursed()).isZero();
        assertThat(s.lines().get(1).offset()).isEqualByComparingTo("1000000");
        assertThat(s.lines().get(1).reimbursed()).isEqualByComparingTo("500000");

        Settlement under = ExpenseRules.settle(lines, new BigDecimal("5000000"), "VND");
        assertThat(under.payable()).isZero();
        assertThat(under.receivable()).isEqualByComparingTo("500000");
        Settlement noAdvance = ExpenseRules.settle(lines, null, "VND");
        assertThat(noAdvance.payable()).isEqualByComparingTo("4500000");
    }

    @Test
    void sellerTaxCode() {
        assertThat(ExpenseRules.validTaxCode("0101234567")).isTrue();
        assertThat(ExpenseRules.validTaxCode("0101234567-001")).isTrue();
        assertThat(ExpenseRules.validTaxCode("01012345")).isFalse();
    }
}
