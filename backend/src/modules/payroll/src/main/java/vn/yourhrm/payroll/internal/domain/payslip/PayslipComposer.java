package vn.yourhrm.payroll.internal.domain.payslip;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import vn.yourhrm.payroll.internal.domain.calc.KernelCodes;
import vn.yourhrm.payroll.internal.domain.payslip.PayslipContent.Header;
import vn.yourhrm.payroll.internal.domain.payslip.PayslipContent.Leave;
import vn.yourhrm.payroll.internal.domain.payslip.PayslipContent.Line;
import vn.yourhrm.payroll.internal.domain.payslip.PayslipContent.Loan;
import vn.yourhrm.payroll.internal.domain.payslip.PayslipContent.Section;
import vn.yourhrm.payroll.internal.domain.payslip.PayslipContent.Totals;
import vn.yourhrm.payroll.internal.domain.payslip.PayslipContent.Ytd;

/**
 * Builds the payslip content from the frozen result lines of an approved run (BR-PAY-100, US-PAY-093). Pure and
 * deterministic: the same lines give the same content.
 * <ul>
 *   <li>Each line goes to one section: retro lines ({@code retro_of_period}) to RETRO; {@code OT_PAY} / {@code NIGHT_PAY}
 *       to OVERTIME; the employee's insurance ({@code SI_EE}, {@code HI_EE}, {@code UI_EE}) to INSURANCE; the union dues
 *       {@code TU_EE} to TRADE_UNION; {@code PIT} to PIT; the employer's contributions and KPCĐ ({@code *_ER},
 *       EMPLOYER_CONTRIBUTION) to EMPLOYER; then by component type EARNING / ALLOWANCE / DEDUCTION. A component's
 *       payslip group overrides the type when it names a section. INFORMATION lines, {@code NET_PAY} and lines hidden
 *       from the payslip are left out.</li>
 *   <li>Lines of the same component, detail and retro month (segments of a mid-period change) are added up; the rate
 *       is kept only when it is the same.</li>
 *   <li>Gross, PIT and net come from the run's employee result (authoritative); the section totals are the sums of
 *       their lines.</li>
 * </ul>
 */
public final class PayslipComposer {

    /** A result line of the run with its component's names and payslip settings. */
    public record SourceLine(String code, String nameVi, String nameEn, String componentType, String detail,
            BigDecimal quantity, BigDecimal rate, BigDecimal amount, LocalDate retroOf, boolean show,
            String payslipGroup, int displayOrder, int lineSeq) {
    }

    /** The employee's result of the run. */
    public record RunAmounts(BigDecimal gross, BigDecimal pit, BigDecimal net) {
    }

    /** A section's code and bilingual name, in payslip order. */
    public record SectionDef(String code, String nameVi, String nameEn) {
    }

    public static final List<SectionDef> SECTIONS = List.of(
            new SectionDef("EARNINGS", "Thu nhập", "Earnings"),
            new SectionDef("ALLOWANCES", "Phụ cấp", "Allowances"),
            new SectionDef("OVERTIME", "Làm thêm giờ", "Overtime"),
            new SectionDef("RETRO", "Truy lĩnh / truy thu", "Retro pay / recoveries"),
            new SectionDef("INSURANCE", "Bảo hiểm bắt buộc (người lao động)", "Compulsory insurance (employee)"),
            new SectionDef("TRADE_UNION", "Đoàn phí công đoàn", "Trade union dues"),
            new SectionDef("PIT", "Thuế thu nhập cá nhân", "Personal income tax"),
            new SectionDef("DEDUCTIONS", "Khấu trừ khác", "Other deductions"),
            new SectionDef("EMPLOYER", "Người sử dụng lao động đóng (BHXH, BHYT, BHTN, KPCĐ)",
                    "Paid by the employer (insurance, union fund)"));

    private static final Set<String> SECTION_CODES = Set.of("EARNINGS", "ALLOWANCES", "OVERTIME", "RETRO",
            "INSURANCE", "TRADE_UNION", "PIT", "DEDUCTIONS", "EMPLOYER");
    private static final Set<String> OVERTIME = Set.of(KernelCodes.OT_PAY, KernelCodes.NIGHT_PAY);
    private static final Set<String> INSURANCE = Set.of(KernelCodes.SI_EE, KernelCodes.HI_EE, KernelCodes.UI_EE);
    private static final Set<String> EMPLOYER = Set.of(KernelCodes.SI_ER, KernelCodes.HI_ER, KernelCodes.UI_ER,
            KernelCodes.OA_OD_ER, KernelCodes.TU_ER);
    private static final Set<String> PAID_DAYS = Set.of(KernelCodes.BASE_SALARY, KernelCodes.LEAVE_PAY);

    private PayslipComposer() {
    }

    public static PayslipContent compose(Header header, List<SourceLine> lines, RunAmounts amounts, Ytd ytd,
            List<Leave> leave, List<Loan> loans) {
        List<SourceLine> ordered = lines.stream()
                .sorted(Comparator.comparingInt(SourceLine::displayOrder).thenComparingInt(SourceLine::lineSeq))
                .toList();
        Map<String, Map<String, Line>> bySection = new LinkedHashMap<>();
        SECTIONS.forEach(d -> bySection.put(d.code(), new LinkedHashMap<>()));
        BigDecimal paidDays = null;
        for (SourceLine l : ordered) {
            if (l.retroOf() == null && PAID_DAYS.contains(l.code()) && l.quantity() != null) {
                paidDays = (paidDays == null ? BigDecimal.ZERO : paidDays).add(l.quantity());
            }
            String section = section(l);
            if (section == null || !l.show() || l.amount() == null) {
                continue;
            }
            String key = l.code() + "|" + Objects.toString(l.detail(), "") + "|" + Objects.toString(l.retroOf(), "");
            bySection.get(section).merge(key, line(l), PayslipComposer::add);
        }
        List<Section> sections = new ArrayList<>();
        Map<String, BigDecimal> totals = new LinkedHashMap<>();
        for (SectionDef d : SECTIONS) {
            List<Line> ls = List.copyOf(bySection.get(d.code()).values());
            BigDecimal total = ls.stream().map(Line::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
            totals.put(d.code(), total);
            if (!ls.isEmpty()) {
                sections.add(new Section(d.code(), d.nameVi(), d.nameEn(), ls, total));
            }
        }
        BigDecimal pit = amounts.pit() != null ? amounts.pit() : totals.get("PIT");
        Totals t = new Totals(nz(amounts.gross()), totals.get("INSURANCE"), totals.get("TRADE_UNION"), nz(pit),
                totals.get("DEDUCTIONS"), nz(amounts.net()), totals.get("EMPLOYER"));
        List<Loan> ls = loans == null ? List.of() : loans;
        BigDecimal outstanding = ls.stream().map(Loan::outstanding).filter(Objects::nonNull)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        Header h = new Header(header.employeeNo(), header.fullName(), header.periodMonth(), header.payDate(),
                header.runNo(), header.runType(), header.currencyCode() == null ? "VND" : header.currencyCode(),
                paidDays);
        return new PayslipContent(PayslipContent.FORMAT, h, sections, t, ytd, leave, ls, outstanding);
    }

    /** The section of a line, or null when it is not shown on the payslip. */
    static String section(SourceLine l) {
        String code = l.code();
        if (KernelCodes.NET_PAY.equals(code)) {
            return null;
        }
        String type = l.componentType() == null ? "" : l.componentType().toUpperCase(Locale.ROOT);
        if (l.retroOf() != null) {
            return "INFORMATION".equals(type) ? null : "RETRO";
        }
        if (OVERTIME.contains(code)) {
            return "OVERTIME";
        }
        if (INSURANCE.contains(code)) {
            return "INSURANCE";
        }
        if (KernelCodes.TU_EE.equals(code)) {
            return "TRADE_UNION";
        }
        if (KernelCodes.PIT.equals(code)) {
            return "PIT";
        }
        if (EMPLOYER.contains(code) || "EMPLOYER_CONTRIBUTION".equals(type)) {
            return "EMPLOYER";
        }
        if ("INFORMATION".equals(type)) {
            return null;
        }
        String group = l.payslipGroup() == null ? null : l.payslipGroup().strip().toUpperCase(Locale.ROOT);
        if (group != null && SECTION_CODES.contains(group) && !"EMPLOYER".equals(group)) {
            return group;
        }
        return switch (type) {
            case "EARNING" -> "EARNINGS";
            case "ALLOWANCE" -> "ALLOWANCES";
            case "DEDUCTION" -> "DEDUCTIONS";
            default -> null;
        };
    }

    private static Line line(SourceLine l) {
        String en = l.nameEn() == null || l.nameEn().isBlank() ? l.nameVi() : l.nameEn();
        return new Line(l.code(), l.nameVi(), en, l.detail(), l.quantity(), l.rate(), l.amount(), l.retroOf());
    }

    private static Line add(Line a, Line b) {
        BigDecimal qty = a.quantity() == null ? b.quantity()
                : b.quantity() == null ? a.quantity() : a.quantity().add(b.quantity());
        BigDecimal rate = a.rate() != null && b.rate() != null && a.rate().compareTo(b.rate()) == 0 ? a.rate() : null;
        return new Line(a.code(), a.nameVi(), a.nameEn(), a.detail(), qty, rate, a.amount().add(b.amount()),
                a.retroOf());
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }
}
