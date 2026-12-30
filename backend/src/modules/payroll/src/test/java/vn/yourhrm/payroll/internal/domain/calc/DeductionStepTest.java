package vn.yourhrm.payroll.internal.domain.calc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static vn.yourhrm.payroll.internal.domain.calc.PayrollKernelTest.amount;
import static vn.yourhrm.payroll.internal.domain.calc.PayrollKernelTest.d;
import static vn.yourhrm.payroll.internal.domain.calc.PayrollKernelTest.has;

import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.Deduction;
import vn.yourhrm.payroll.internal.domain.calc.CalcResult.Recovery;
import vn.yourhrm.payroll.internal.domain.calc.PayrollKernelTest.Case;

/**
 * The deduction step of the kernel (US-PAY-089, US-PAY-091/092; BR-PAY-091..093). A full January on 20,000,000 gross
 * nets 17,460,000 after SI (2,100,000) and PIT (440,000) — the base of percentages and of the damage cap. The 30% cap
 * is the BRD example {@code [verify-legal]}.
 */
class DeductionStepTest {

    static Deduction fixed(String ref, String type, String amount, String remaining) {
        return new Deduction(ref, "LOAN".equals(type) || "ADVANCE".equals(type) ? "LOAN" : "ORDER", type,
                "D_" + type, null, 1, d(amount), null, null, null, remaining == null ? null : d(remaining), false);
    }

    static Recovery recovery(CalcResult r, String ref) {
        return r.recoveries().stream().filter(x -> x.ref().equals(ref)).findFirst().orElseThrow();
    }

    static Case base() {
        Case c = new Case().gross("20000000");
        c.law.put(PayrollLegalKeys.DEDUCTION_DAMAGE_CAP_PCT, d("30"));
        return c;
    }

    @Test
    void recoveredInPriorityOrderAndTheShortfallIsCarried() {
        Case c = base();
        c.deductions.add(fixed("L1", "LOAN", "5000000", "20000000"));
        c.deductions.add(fixed("A1", "ADVANCE", "10000000", "10000000"));
        c.deductions.add(fixed("C1", "COURT_ORDER", "4000000", null));
        CalcResult r = c.run();
        // court 4,000,000 -> advance 10,000,000 -> loan: only 3,460,000 left
        assertThat(recovery(r, "C1").recovered()).isEqualByComparingTo("4000000");
        assertThat(recovery(r, "A1").recovered()).isEqualByComparingTo("10000000");
        Recovery loan = recovery(r, "L1");
        assertThat(loan.due()).isEqualByComparingTo("5000000");
        assertThat(loan.recovered()).isEqualByComparingTo("3460000");
        assertThat(loan.carried()).isEqualByComparingTo("1540000");
        assertThat(loan.reason()).isEqualTo("NET_INSUFFICIENT");
        assertThat(recovery(r, "C1").reason()).isNull();
        assertThat(amount(r, "D_LOAN")).isEqualByComparingTo("3460000");
        assertThat(r.totals().deductions()).isEqualByComparingTo("17460000");
        assertThat(r.totals().net()).isEqualByComparingTo("0");
        assertThat(has(r, "deduction-carried-forward")).isTrue();
        // PIT and SI are not affected by the step
        assertThat(r.totals().pit()).isEqualByComparingTo("440000");
    }

    @Test
    void thePriorityOrderIsConfigurable() {
        Case c = base();
        c.deductionOrder = List.of("LOAN", "ADVANCE");
        c.deductions.add(fixed("L1", "LOAN", "15000000", null));
        c.deductions.add(fixed("A1", "ADVANCE", "5000000", null));
        CalcResult r = c.run();
        assertThat(recovery(r, "L1").recovered()).isEqualByComparingTo("15000000");
        assertThat(recovery(r, "A1").recovered()).isEqualByComparingTo("2460000");
        assertThat(recovery(r, "A1").carried()).isEqualByComparingTo("2540000");
    }

    @Test
    void damageCompensationIsCappedAtThirtyPercentOfTheNetAfterSiAndPit() {
        Case c = base();
        c.deductions.add(new Deduction("D1", "ORDER", "DAMAGE_COMPENSATION", "BOI_THUONG", "Bồi thường", 1,
                d("4000000"), null, null, d("30"), d("50000000"), false));
        c.deductions.add(new Deduction("D2", "ORDER", "DAMAGE_COMPENSATION", "BOI_THUONG", "Bồi thường", 2,
                d("4000000"), null, null, d("30"), null, false));
        CalcResult r = c.run();
        // cap 17,460,000 x 30% = 5,238,000 shared by both orders
        assertThat(recovery(r, "D1").recovered()).isEqualByComparingTo("4000000");
        Recovery second = recovery(r, "D2");
        assertThat(second.recovered()).isEqualByComparingTo("1238000");
        assertThat(second.carried()).isEqualByComparingTo("2762000");
        assertThat(second.reason()).isEqualTo("CAP");
        assertThat(r.totals().net()).isEqualByComparingTo("12222000");

        // a lower cap on the order wins
        Case lower = base();
        lower.deductions.add(new Deduction("D3", "ORDER", "DAMAGE_COMPENSATION", "BOI_THUONG", null, 1,
                d("4000000"), null, null, d("10"), null, false));
        assertThat(recovery(lower.run(), "D3").recovered()).isEqualByComparingTo("1746000");

        // the legal cap is required as soon as a damage order exists
        Case noLaw = new Case().gross("20000000");
        noLaw.deductions.add(new Deduction("D4", "ORDER", "DAMAGE_COMPENSATION", "BOI_THUONG", null, 1,
                d("1000"), null, null, d("30"), null, false));
        assertThatThrownBy(noLaw::run).isInstanceOf(CalcError.class)
                .extracting(e -> ((CalcError) e).code()).isEqualTo("legal-parameter-missing");
    }

    @Test
    void percentOrdersCarryAndRemainingIsNeverExceeded() {
        Case c = base();
        c.deductions.add(new Deduction("P1", "ORDER", "COURT_ORDER", "THI_HANH_AN", null, 1, null, d("25"),
                d("100000"), null, null, false));
        c.deductions.add(fixed("O1", "OTHER", "500000", "200000"));
        CalcResult r = c.run();
        // 17,460,000 x 25% = 4,365,000 + 100,000 carried
        assertThat(recovery(r, "P1").due()).isEqualByComparingTo("4465000");
        assertThat(recovery(r, "O1").due()).isEqualByComparingTo("200000");
        assertThat(recovery(r, "O1").recovered()).isEqualByComparingTo("200000");
        assertThat(r.exceptions()).noneMatch(x -> x.code().equals("deduction-carried-forward"));
    }

    @Test
    void theRemainingBalanceIsDueOnTheLastPay() {
        Case c = base();
        c.end = LocalDate.of(2027, 1, 20);
        c.deductions.add(new Deduction("L1", "LOAN", "LOAN", KernelCodes.LOAN_RECOVERY, null, 1, d("1000000"),
                null, null, null, d("3000000"), true));
        CalcResult r = c.run();
        assertThat(recovery(r, "L1").due()).isEqualByComparingTo("3000000");
        assertThat(recovery(r, "L1").recovered()).isEqualByComparingTo("3000000");

        // still employed: only the instalment
        Case stays = base();
        stays.deductions.add(new Deduction("L1", "LOAN", "LOAN", KernelCodes.LOAN_RECOVERY, null, 1,
                d("1000000"), null, null, null, d("3000000"), true));
        assertThat(recovery(stays.run(), "L1").recovered()).isEqualByComparingTo("1000000");
    }

    @Test
    void aNetEmployeeKeepsTheGrossUpAndThenRepays() {
        Case c = base();
        c.salaries.clear();
        c.net("17460000");
        c.deductions.add(fixed("L1", "LOAN", "1000000", null));
        CalcResult r = c.run();
        assertThat(r.grossedUp().base()).isEqualByComparingTo("20000000");
        assertThat(r.totals().net()).isEqualByComparingTo("16460000");
    }

    /** PAY-P2C-09: a material liability is settled on exit within the damage cap; a balance left raises a WARNING. */
    @Test
    void damageLeftOnExitIsWarned() {
        Deduction liability = new Deduction("ML1", "ORDER", "DAMAGE_COMPENSATION", "DAMAGE_COMPENSATION", null, 2,
                d("2000000"), null, null, null, d("20000000"), true);
        Case running = base();
        running.deductions.add(liability);
        CalcResult r = running.run();
        assertThat(recovery(r, "ML1").recovered()).isEqualByComparingTo("2000000");
        assertThat(has(r, "damage-compensation-open-on-exit")).isFalse();

        Case leaving = base();
        leaving.end = LocalDate.of(2027, 1, 31);
        leaving.deductions.add(liability);
        r = leaving.run();
        // whole balance due on exit, capped at 30% x 17,460,000 = 5,238,000; the order keeps the rest
        assertThat(recovery(r, "ML1").due()).isEqualByComparingTo("20000000");
        assertThat(recovery(r, "ML1").recovered()).isEqualByComparingTo("5238000");
        assertThat(recovery(r, "ML1").reason()).isEqualTo("CAP");
        assertThat(has(r, "damage-compensation-open-on-exit")).isTrue();
    }
}
