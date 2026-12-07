package vn.yourhrm.payroll.internal.domain.payslip;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import vn.yourhrm.payroll.internal.domain.payslip.PayslipComposer.RunAmounts;
import vn.yourhrm.payroll.internal.domain.payslip.PayslipComposer.SourceLine;
import vn.yourhrm.payroll.internal.domain.payslip.PayslipContent.Header;
import vn.yourhrm.payroll.internal.domain.payslip.PayslipContent.Section;

/** US-PAY-093: sections, merged segments, hidden and information lines, totals and the template's field values. */
class PayslipComposerTest {

    static final LocalDate JAN = LocalDate.of(2027, 1, 1);

    static SourceLine line(String code, String type, String detail, String qty, String amount, LocalDate retro,
            boolean show, int seq) {
        return new SourceLine(code, code + " vi", code + " en", type, detail, qty == null ? null : new BigDecimal(qty),
                null, new BigDecimal(amount), retro, show, null, 0, seq);
    }

    static PayslipContent sample() {
        List<SourceLine> lines = List.of(
                line("BASE_SALARY", "EARNING", null, "10", "8000000", null, true, 1),
                line("BASE_SALARY", "EARNING", null, "14", "12000000", null, true, 2),
                line("LEAVE_PAY", "EARNING", null, "2", "1500000", null, true, 3),
                line("MEAL", "ALLOWANCE", null, null, "730000", null, true, 4),
                line("OT_PAY", "EARNING", "OT_WEEKDAY", "8", "1442308", null, true, 5),
                line("OT_PAY", "EARNING", "OT_SUNDAY", "4", "1000000", null, true, 6),
                line("BONUS_FIX", "EARNING", null, null, "500000", JAN.minusMonths(1), true, 7),
                line("SI_EE", "DEDUCTION", null, null, "1600000", null, true, 8),
                line("HI_EE", "DEDUCTION", null, null, "300000", null, true, 9),
                line("UI_EE", "DEDUCTION", null, null, "200000", null, true, 10),
                line("TU_EE", "DEDUCTION", null, null, "100000", null, true, 11),
                line("PIT", "DEDUCTION", null, null, "440000", null, true, 12),
                line("LOAN_RECOVERY", "DEDUCTION", null, null, "1000000", null, true, 13),
                line("SI_ER", "EMPLOYER_CONTRIBUTION", null, null, "3500000", null, true, 14),
                line("TU_ER", "EMPLOYER_CONTRIBUTION", null, null, "400000", null, true, 15),
                line("SECRET", "ALLOWANCE", null, null, "1", null, false, 16),
                line("UNPAID_DEDUCTION", "INFORMATION", null, "1", "-700000", null, true, 17),
                line("NET_PAY", "INFORMATION", null, null, "19000000", null, true, 18));
        return PayslipComposer.compose(new Header("NV1", "Lê Thị Lương", JAN, LocalDate.of(2027, 2, 5), "R-1",
                        "REGULAR", null, null),
                lines, new RunAmounts(new BigDecimal("25172308"), new BigDecimal("440000"),
                        new BigDecimal("21532308")),
                new PayslipContent.Ytd(2027, new BigDecimal("25172308"), null, new BigDecimal("2100000"),
                        new BigDecimal("440000"), new BigDecimal("21532308")),
                List.of(new PayslipContent.Leave("AL", 2027, new BigDecimal("11.50"))),
                List.of(new PayslipContent.Loan("LN-1", "LOAN", new BigDecimal("1000000"), new BigDecimal("4000000"))));
    }

    @Test
    void linesAreGroupedIntoSectionsInPayslipOrder() {
        PayslipContent c = sample();
        assertThat(c.format()).isEqualTo(PayslipContent.FORMAT);
        assertThat(c.sections()).extracting(Section::code).containsExactly("EARNINGS", "ALLOWANCES", "OVERTIME",
                "RETRO", "INSURANCE", "TRADE_UNION", "PIT", "DEDUCTIONS", "EMPLOYER");
        Section earnings = c.sections().getFirst();
        // the two segments of the base salary are one line
        assertThat(earnings.lines()).hasSize(2);
        assertThat(earnings.lines().getFirst().amount()).isEqualByComparingTo("20000000");
        assertThat(earnings.lines().getFirst().quantity()).isEqualByComparingTo("24");
        assertThat(earnings.total()).isEqualByComparingTo("21500000");
        // OT categories stay apart; hidden and information lines are left out
        assertThat(c.sections().get(2).lines()).hasSize(2);
        assertThat(c.sections().get(1).lines()).extracting(PayslipContent.Line::code).containsExactly("MEAL");
        assertThat(c.sections().get(3).lines().getFirst().retroOf()).isEqualTo(JAN.minusMonths(1));
        assertThat(c.header().paidDays()).isEqualByComparingTo("26");
        assertThat(c.header().currencyCode()).isEqualTo("VND");
    }

    @Test
    void totalsComeFromTheRunAndTheSections() {
        PayslipContent c = sample();
        assertThat(c.totals().gross()).isEqualByComparingTo("25172308");
        assertThat(c.totals().net()).isEqualByComparingTo("21532308");
        assertThat(c.totals().insurance()).isEqualByComparingTo("2100000");
        assertThat(c.totals().tradeUnion()).isEqualByComparingTo("100000");
        assertThat(c.totals().pit()).isEqualByComparingTo("440000");
        assertThat(c.totals().deductions()).isEqualByComparingTo("1000000");
        assertThat(c.totals().employerContributions()).isEqualByComparingTo("3900000");
        assertThat(c.loanOutstanding()).isEqualByComparingTo("4000000");
    }

    @Test
    void templateFieldsAreVndFormattedTextBlocks() {
        Map<String, Object> v = PayslipFields.values(sample());
        assertThat(v.keySet()).containsExactlyInAnyOrderElementsOf(PayslipFields.KEYS);
        assertThat(v.get("net.amount")).isEqualTo("21.532.308");
        assertThat(v.get("period.month")).isEqualTo("01/2027");
        assertThat(v.get("period.pay_date")).isEqualTo("05/02/2027");
        assertThat(v.get("paid_days")).isEqualTo("26");
        assertThat(v.get("insurance.si")).isEqualTo("1.600.000");
        assertThat(v.get("employer.kpcd")).isEqualTo("400.000");
        assertThat(v.get("earnings.lines")).isEqualTo(
                "BASE_SALARY vi / BASE_SALARY en × 24: 20.000.000\nLEAVE_PAY vi / LEAVE_PAY en × 2: 1.500.000");
        assertThat((String) v.get("overtime.lines")).contains("- OT_WEEKDAY × 8: 1.442.308");
        assertThat((String) v.get("retro.lines")).contains("(tháng / month 12/2026)");
        assertThat(v.get("leave.lines")).isEqualTo("AL 2027: 11,5"); // no name in the snapshot: code + year (FE-BUG-033)
        assertThat((String) v.get("loans.lines")).contains("còn nợ / outstanding 4.000.000");
        assertThat(v.get("ytd.taxable")).isEqualTo("");
        assertThat(v.get("deductions.lines")).isEqualTo("LOAN_RECOVERY vi / LOAN_RECOVERY en: 1.000.000");
    }

    @Test
    void vndHasNoDecimalsAndNegativeAmountsKeepTheirSign() {
        assertThat(PayslipFields.money(new BigDecimal("1234567.5000"))).isEqualTo("1.234.568");
        assertThat(PayslipFields.money(new BigDecimal("-700000"))).isEqualTo("-700.000");
        assertThat(PayslipFields.money(BigDecimal.ZERO)).isEqualTo("0");
        assertThat(PayslipFields.quantity(new BigDecimal("26.0000"))).isEqualTo("26");
        assertThat(PayslipFields.quantity(new BigDecimal("1E+2"))).isEqualTo("100");
    }
}
