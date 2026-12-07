package vn.yourhrm.payroll.internal.domain.payslip;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * The frozen content of a payslip (BR-PAY-100, US-PAY-093; Bộ luật Lao động Điều 95(3)), format {@link #FORMAT}: the
 * bilingual (VN / EN) lines of the approved run grouped in sections, the totals, the year-to-date figures, the leave
 * balances and the loan balances as of the approval. Stored once in {@code pay.payslip.content} (P2) and rendered into
 * the PDF through the template's merge fields ({@link PayslipFields}); never put into events.
 */
public record PayslipContent(String format, Header header, List<Section> sections, Totals totals, Ytd ytd,
        List<Leave> leave, List<Loan> loans, BigDecimal loanOutstanding) {

    public static final String FORMAT = "pay.payslip/1";

    public PayslipContent {
        sections = sections == null ? List.of() : List.copyOf(sections);
        leave = leave == null ? List.of() : List.copyOf(leave);
        loans = loans == null ? List.of() : List.copyOf(loans);
    }

    /** @param paidDays days paid at the contract basis (worked + paid leave / holidays), null when not day-based */
    public record Header(String employeeNo, String fullName, LocalDate periodMonth, LocalDate payDate, String runNo,
            String runType, String currencyCode, BigDecimal paidDays) {
    }

    /** One section: EARNINGS, ALLOWANCES, OVERTIME, RETRO, INSURANCE, TRADE_UNION, PIT, DEDUCTIONS or EMPLOYER. */
    public record Section(String code, String nameVi, String nameEn, List<Line> lines, BigDecimal total) {

        public Section {
            lines = lines == null ? List.of() : List.copyOf(lines);
        }
    }

    /**
     * A payslip line: one component (and OT category / retro month) of the run.
     *
     * @param detail  the OT category or other detail of the line, null when none
     * @param retroOf the origin month of a retro line (truy lĩnh / truy thu), null otherwise
     */
    public record Line(String code, String nameVi, String nameEn, String detail, BigDecimal quantity,
            BigDecimal rate, BigDecimal amount, LocalDate retroOf) {
    }

    /**
     * @param insurance             compulsory insurance of the employee (BHXH + BHYT + BHTN)
     * @param tradeUnion            trade-union dues of the employee (đoàn phí)
     * @param deductions            the other deductions (loans, advances, deduction orders)
     * @param employerContributions what the employer pays on top (insurance, KPCĐ); information only
     */
    public record Totals(BigDecimal gross, BigDecimal insurance, BigDecimal tradeUnion, BigDecimal pit,
            BigDecimal deductions, BigDecimal net, BigDecimal employerContributions) {
    }

    /** Year-to-date of the employment at the legal entity, this payslip included (tax year of the run). */
    public record Ytd(int taxYear, BigDecimal gross, BigDecimal taxable, BigDecimal insurance, BigDecimal pit,
            BigDecimal net) {
    }

    /**
     * Days of a balance-tracked leave type still available when the payslip was issued: T&amp;A's ledger balance minus
     * the days pending requests reserve, the figure a new leave request is checked against (FE-BUG-033).
     *
     * @param nameVi the leave type's name (null on payslips issued before names were carried: show the code)
     */
    public record Leave(String leaveTypeCode, int leaveYear, BigDecimal remaining, String nameVi, String nameEn) {

        public Leave(String leaveTypeCode, int leaveYear, BigDecimal remaining) {
            this(leaveTypeCode, leaveYear, remaining, null, null);
        }
    }

    /** A loan or advance: what this run recovered and what is still owed after it. */
    public record Loan(String loanNo, String loanType, BigDecimal recovered, BigDecimal outstanding) {
    }
}
