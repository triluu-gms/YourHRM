package vn.yourhrm.payroll.internal.domain.calc;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * The result of one employment and one pay period (US-PAY-043): lines per component and segment, the totals of the
 * gross-to-net pipeline and the exceptions (BR-PAY-074; never auto-corrected).
 *
 * @param segments  the segments the period was split into (BR-PAY-024)
 * @param lines     result lines in a stable order (segment, then pipeline order, then code)
 * @param grossedUp NET employee: the base salary found by the gross-up (null for GROSS)
 * @param pit       the PIT withholding of the run (the row of {@code pay.pit_withholding}); null when the employment
 *                  does not cover the period
 * @param recoveries what the deduction step recovered of each loan, advance and deduction order and what it carries
 *                   forward (BR-PAY-091..093); the run records them when it is approved
 */
public record CalcResult(List<Segment> segments, List<Line> lines, Totals totals, GrossUp grossedUp,
        List<Contribution> contributions, List<Exception> exceptions, Pit pit, List<Recovery> recoveries) {

    public CalcResult {
        segments = List.copyOf(segments);
        lines = List.copyOf(lines);
        contributions = contributions == null ? List.of() : List.copyOf(contributions);
        exceptions = List.copyOf(exceptions);
        recoveries = recoveries == null ? List.of() : List.copyOf(recoveries);
    }

    public CalcResult(List<Segment> segments, List<Line> lines, Totals totals, GrossUp grossedUp,
            List<Contribution> contributions, List<Exception> exceptions, Pit pit) {
        this(segments, lines, totals, grossedUp, contributions, exceptions, pit, null);
    }

    /**
     * The recovery of one loan, advance or deduction order in the period (US-PAY-089, US-PAY-091/092).
     *
     * @param ref       the {@link CalcInput.Deduction#ref} (loan or deduction-order id)
     * @param source    LOAN or ORDER
     * @param due       the amount due this period (carried part included; the whole balance on exit)
     * @param recovered the amount deducted (a DEDUCTION line of {@code componentCode})
     * @param carried   {@code due - recovered}, carried to the next run
     * @param reason    why something is carried: CAP (damage-compensation cap) or NET_INSUFFICIENT; null when none
     */
    public record Recovery(String ref, String source, String orderType, String componentCode, BigDecimal due,
            BigDecimal recovered, BigDecimal carried, String reason) {
    }

    /**
     * The contribution of one insurance type in the month (BRD 04 §4.3; the row of {@code pay.si_contribution}).
     *
     * @param type      SI, HI, UI, OA_OD or TU (trade union: employee = dues, employer = KPCĐ)
     * @param status    CONTRIBUTE, EXEMPT (maternity: counted, nothing due), NO_CONTRIBUTION (days without work
     *                  and pay reach the threshold) or NOT_PARTICIPATING
     * @param reason    MATERNITY or NONWORK_DAYS when nothing is due
     * @param basis     the declared basis after floor and cap
     * @param cap       the cap applied (null for TU)
     * @param eeRatePct employee rate in percent (null when the type has none)
     * @param erRatePct employer rate in percent
     */
    public record Contribution(String type, String status, String reason, BigDecimal basis, BigDecimal cap,
            BigDecimal eeRatePct, BigDecimal erRatePct, BigDecimal employee, BigDecimal employer) {
    }

    /**
     * The PIT withholding of one run (BR-PAY-050..054, 060, 062, 081; {@code pay.pit_withholding}). Amounts of this
     * run unless stated; the assessable income and the month total are month-cumulative (BR-PAY-052).
     *
     * @param taxMonth           first day of the tax month
     * @param residency          RESIDENT or NON_RESIDENT
     * @param method             PROGRESSIVE, FLAT_10 (casual rate), FLAT_20 (non-resident rate) or NONE
     * @param basis              why no tax or a flat rate: COMMITMENT (08/CK-TNCN), BELOW_THRESHOLD, OVERRIDE, or null
     * @param familyApplied      the family deduction was applied (PIT-primary employment, resident, progressive)
     * @param taxable            taxable income of this run
     * @param exempt             PIT-exempt income of this run
     * @param insurance          employee compulsory insurance of this run
     * @param selfDeduction      self deduction of the month (once)
     * @param dependants         dependants counted in the month
     * @param dependantDeduction dependant deduction of the month
     * @param otherDeductions    PIT-deductible deductions of this run (voluntary pension within its cap, charity)
     * @param assessable         thu nhập tính thuế of the month so far (every run of the month)
     * @param monthTotal         the PIT due on the month so far
     * @param alreadyWithheld    PIT withheld by earlier runs of the month
     * @param amount             PIT withheld by this run ({@code monthTotal - alreadyWithheld} for cumulative methods)
     * @param borneByEmployer    PIT the employer bears on a NET package (BR-PAY-062)
     */
    public record Pit(LocalDate taxMonth, String residency, String method, String basis,
            boolean familyApplied, BigDecimal taxable, BigDecimal exempt, BigDecimal insurance,
            BigDecimal selfDeduction, int dependants, BigDecimal dependantDeduction, BigDecimal otherDeductions,
            BigDecimal assessable, BigDecimal monthTotal, BigDecimal alreadyWithheld, BigDecimal amount,
            BigDecimal borneByEmployer) {
    }

    /**
     * @param from      first day, inclusive
     * @param to        last day, inclusive
     * @param paidDays  days paid by the employer (worked + paid leave + holidays)
     * @param stdDays   standard days of the segment
     * @param reasons   why the segment starts here: PERIOD_START, HIRE, SALARY, LEGAL
     */
    public record Segment(LocalDate from, LocalDate to, String payBasis, BigDecimal base, BigDecimal paidDays,
            BigDecimal workedDays, BigDecimal leaveDays, BigDecimal unpaidDays, BigDecimal siLeaveDays,
            BigDecimal stdDays, List<String> reasons) {
    }

    /**
     * One line.
     *
     * @param kind      EARNING, ALLOWANCE, DEDUCTION, EMPLOYEE_CONTRIBUTION, EMPLOYER_CONTRIBUTION, TAX, INFORMATION
     * @param detail    sub-key (OT category, insurance type, PIT method ...), may be null
     * @param quantity  days / hours the amount is for, may be null
     * @param rate      unit rate, may be null
     * @param taxable   the PIT-taxable part of an earning (0 for exempt; null for non-earnings)
     * @param exempt    the PIT-exempt part of an earning
     */
    public record Line(String code, String name, String kind, String detail, LocalDate segmentFrom,
            LocalDate segmentTo, BigDecimal quantity, BigDecimal rate, BigDecimal amountUnrounded, BigDecimal amount,
            BigDecimal taxable, BigDecimal exempt) {
    }

    /**
     * The pipeline (gross → insurance → taxable → assessable → PIT → deductions → net).
     *
     * @param taxableIncome  thu nhập chịu thuế
     * @param assessable     thu nhập tính thuế (after SI and family deductions)
     */
    public record Totals(BigDecimal gross, BigDecimal employeeInsurance, BigDecimal employerInsurance,
            BigDecimal taxableIncome, BigDecimal familyDeduction, BigDecimal assessable, BigDecimal pit,
            BigDecimal deductions, BigDecimal net) {
    }

    /**
     * @param target      the net the agreed net requires for the period (prorated) plus net-guaranteed allowances
     * @param base        the monthly gross base salary found
     * @param iterations  bisection steps used (at most 40)
     * @param employerPit the PIT borne by the employer on the net-guaranteed package
     */
    public record GrossUp(BigDecimal target, BigDecimal base, int iterations, BigDecimal employerPit) {
    }

    /** @param severity ERROR blocks a run from being submitted; WARNING is shown */
    public record Exception(String code, String severity, String message) {
    }
}
