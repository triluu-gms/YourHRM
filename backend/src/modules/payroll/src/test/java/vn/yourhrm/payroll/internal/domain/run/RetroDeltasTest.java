package vn.yourhrm.payroll.internal.domain.run;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.AttendanceLine;
import vn.yourhrm.payroll.internal.domain.calc.CalcResult;
import vn.yourhrm.payroll.internal.domain.run.RetroDeltas.Amount;
import vn.yourhrm.payroll.internal.domain.run.RetroDeltas.Delta;
import vn.yourhrm.payroll.internal.domain.run.RetroDeltas.RetroLine;

/** US-PAY-086 (decision P14-03): retro deltas of an origin period. */
class RetroDeltasTest {

    static final LocalDate JAN1 = LocalDate.of(2027, 1, 1);
    static final LocalDate JAN31 = LocalDate.of(2027, 1, 31);

    static CalcResult.Line line(String code, String kind, String amount, String taxable) {
        BigDecimal a = new BigDecimal(amount);
        return new CalcResult.Line(code, code, kind, null, JAN1, JAN31, null, null, a, a,
                taxable == null ? null : new BigDecimal(taxable), null);
    }

    static Amount paid(String code, String kind, String amount, String taxable) {
        return new Amount(code, kind, new BigDecimal(amount), taxable == null ? null : new BigDecimal(taxable));
    }

    @Test
    void retroLinesAreAddedToTheirOriginalSegment() {
        List<AttendanceLine> origin = List.of(new AttendanceLine(JAN1, JAN31, "WORKED_DAYS", new BigDecimal("26"),
                false));
        List<AttendanceLine> out = RetroDeltas.withRetroLines(origin, List.of(
                new RetroLine(JAN1, "RETRO.WORKED_DAYS", new BigDecimal("-2"), false),
                new RetroLine(JAN1, "UNPAID_LEAVE_DAYS", new BigDecimal("2"), false)), JAN31);
        assertThat(out).containsExactly(
                new AttendanceLine(JAN1, JAN31, "WORKED_DAYS", new BigDecimal("24"), false),
                new AttendanceLine(JAN1, JAN31, "UNPAID_LEAVE_DAYS", new BigDecimal("2"), false));
    }

    @Test
    void theDeltaIsTheRecalculationLessWhatWasPaidIncludingEarlierRetro() {
        Map<String, Amount> origin = Map.of(
                "BASE_SALARY", paid("BASE_SALARY", "EARNING", "20000000", "20000000"),
                "SI_EE", paid("SI_EE", "EMPLOYEE_CONTRIBUTION", "1600000", null),
                "PIT", paid("PIT", "TAX", "440000", null),
                "LOAN_RECOVERY", paid("LOAN_RECOVERY", "DEDUCTION", "500000", null),
                "PC_DIEN_THOAI", paid("PC_DIEN_THOAI", "ALLOWANCE", "300000", "300000"));
        Map<String, Amount> earlier = Map.of("BASE_SALARY", paid("BASE_SALARY", null, "500000", "500000"));
        List<CalcResult.Line> now = List.of(
                line("BASE_SALARY", "EARNING", "10000000", "10000000"),
                line("BASE_SALARY", "EARNING", "11000000", "11000000"),
                line("SI_EE", "EMPLOYEE_CONTRIBUTION", "1680000", null),
                line("PIT", "TAX", "999", null),
                line("PC_DIEN_THOAI", "ALLOWANCE", "300000", "300000"),
                line("TU_EE", "DEDUCTION", "100000", null));
        List<Delta> d = RetroDeltas.deltas(origin, earlier, now);
        assertThat(d).extracting(Delta::code).containsExactly("BASE_SALARY", "SI_EE", "TU_EE");
        assertThat(d.get(0).delta()).isEqualByComparingTo("500000");
        assertThat(d.get(0).original()).isEqualByComparingTo("20500000");
        assertThat(d.get(0).taxableDelta()).isEqualByComparingTo("500000");
        assertThat(d.get(1).delta()).isEqualByComparingTo("80000");
        assertThat(d.get(1).taxableDelta()).isNull();
        assertThat(d.get(2).delta()).isEqualByComparingTo("100000");
    }

    @Test
    void aComponentNoLongerPaidIsRecoveredAndNothingChangedIsNoDelta() {
        Map<String, Amount> origin = Map.of("PC_AN_TRUA", paid("PC_AN_TRUA", "ALLOWANCE", "730000", "0"));
        assertThat(RetroDeltas.deltas(origin, Map.of(), List.of()))
                .containsExactly(new Delta("PC_AN_TRUA", "ALLOWANCE", new BigDecimal("730000"), BigDecimal.ZERO,
                        new BigDecimal("-730000"), BigDecimal.ZERO));
        assertThat(RetroDeltas.deltas(origin, Map.of(), List.of(line("PC_AN_TRUA", "ALLOWANCE", "730000", "0"))))
                .isEmpty();
    }

    @Test
    void whatACalculationPaidLeavesOutItsOwnRetroLinesAndDeltasBecomeRetroAdjustments() {
        CalcResult.Line retro = new CalcResult.Line("BASE_SALARY", "x", "EARNING", "RETRO:2026-12", JAN1, JAN31,
                null, null, new BigDecimal("400000"), new BigDecimal("400000"), new BigDecimal("400000"), null);
        Map<String, Amount> paid = RetroDeltas.amounts(List.of(line("BASE_SALARY", "EARNING", "20000000",
                "20000000"), retro, line("SI_EE", "EMPLOYEE_CONTRIBUTION", "1600000", null)));
        assertThat(paid.get("BASE_SALARY").amount()).isEqualByComparingTo("20000000");
        assertThat(paid.get("SI_EE").taxable()).isEqualByComparingTo("0");
        List<Delta> d = RetroDeltas.deltas(paid, Map.of(), List.of(line("BASE_SALARY", "EARNING", "24000000",
                "24000000"), line("SI_EE", "EMPLOYEE_CONTRIBUTION", "1920000", null)));
        LocalDate feb1 = LocalDate.of(2027, 2, 1);
        assertThat(RetroDeltas.adjustments(d, JAN1, feb1, LocalDate.of(2027, 2, 28))).satisfiesExactly(
                a -> {
                    assertThat(a.detail()).isEqualTo("RETRO:2027-01");
                    assertThat(a.name()).isEqualTo("BASE_SALARY (truy lĩnh 01/2027)");
                    assertThat(a.amount()).isEqualByComparingTo("4000000");
                    assertThat(a.taxable()).isEqualByComparingTo("4000000");
                    assertThat(a.from()).isEqualTo(feb1);
                },
                a -> {
                    assertThat(a.kind()).isEqualTo("EMPLOYEE_CONTRIBUTION");
                    assertThat(a.amount()).isEqualByComparingTo("320000");
                    assertThat(a.taxable()).isNull();
                });
    }
}
