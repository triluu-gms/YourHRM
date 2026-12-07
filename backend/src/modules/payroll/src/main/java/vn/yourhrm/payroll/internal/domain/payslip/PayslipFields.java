package vn.yourhrm.payroll.internal.domain.payslip;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import vn.yourhrm.payroll.internal.domain.payslip.PayslipContent.Line;
import vn.yourhrm.payroll.internal.domain.payslip.PayslipContent.Section;

/**
 * The merge-field values of a payslip template (US-PAY-093, NFR-PAY-011): Core's templates take scalar text fields
 * only, so each section is one text block ({@code *.lines}, one line per row "Tên / Name [- detail] [× qty]: amount",
 * separated by new lines; templates show it with {@code white-space: pre-line}) plus its total. Amounts are VND
 * without decimals and with '.' as thousands separator ("17.460.000"); quantities use ',' as decimal separator; dates
 * are dd/MM/yyyy, months MM/yyyy. Every field always has a value ("" when empty), so any template using a subset of
 * them can be rendered.
 */
public final class PayslipFields {

    public static final List<String> KEYS = List.of(
            "employee.no", "employee.name", "period.month", "period.pay_date", "run.no", "paid_days",
            "earnings.lines", "earnings.total", "allowances.lines", "allowances.total",
            "overtime.lines", "overtime.total", "retro.lines", "retro.total",
            "insurance.si", "insurance.hi", "insurance.ui", "insurance.total", "trade_union.dues", "pit.amount",
            "deductions.lines", "deductions.total", "employer.lines", "employer.kpcd", "employer.total",
            "gross.amount", "net.amount",
            "ytd.gross", "ytd.taxable", "ytd.insurance", "ytd.pit", "ytd.net",
            "leave.lines", "loans.lines", "loans.outstanding");

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("MM/yyyy");

    private PayslipFields() {
    }

    public static Map<String, Object> values(PayslipContent c) {
        Map<String, Section> s = c.sections().stream()
                .collect(Collectors.toMap(Section::code, Function.identity()));
        Map<String, Object> v = new LinkedHashMap<>();
        var h = c.header();
        v.put("employee.no", nz(h.employeeNo()));
        v.put("employee.name", nz(h.fullName()));
        v.put("period.month", h.periodMonth() == null ? "" : MONTH.format(h.periodMonth()));
        v.put("period.pay_date", h.payDate() == null ? "" : DATE.format(h.payDate()));
        v.put("run.no", nz(h.runNo()));
        v.put("paid_days", h.paidDays() == null ? "" : quantity(h.paidDays()));
        for (String code : List.of("EARNINGS", "ALLOWANCES", "OVERTIME", "RETRO", "DEDUCTIONS", "EMPLOYER")) {
            String key = code.toLowerCase(Locale.ROOT);
            Section sec = s.get(code);
            v.put(key + ".lines", sec == null ? "" : lines(sec.lines()));
            v.put(key + ".total", money(sec == null ? BigDecimal.ZERO : sec.total()));
        }
        v.put("insurance.si", money(amount(s.get("INSURANCE"), "SI_EE")));
        v.put("insurance.hi", money(amount(s.get("INSURANCE"), "HI_EE")));
        v.put("insurance.ui", money(amount(s.get("INSURANCE"), "UI_EE")));
        v.put("insurance.total", money(c.totals().insurance()));
        v.put("trade_union.dues", money(c.totals().tradeUnion()));
        v.put("pit.amount", money(c.totals().pit()));
        v.put("employer.kpcd", money(amount(s.get("EMPLOYER"), "TU_ER")));
        v.put("gross.amount", money(c.totals().gross()));
        v.put("net.amount", money(c.totals().net()));
        var y = c.ytd();
        v.put("ytd.gross", y == null ? "" : money(y.gross()));
        v.put("ytd.taxable", y == null ? "" : money(y.taxable()));
        v.put("ytd.insurance", y == null ? "" : money(y.insurance()));
        v.put("ytd.pit", y == null ? "" : money(y.pit()));
        v.put("ytd.net", y == null ? "" : money(y.net()));
        v.put("leave.lines", c.leave().stream()
                .map(l -> (l.nameVi() != null ? l.nameVi() : l.leaveTypeCode()) + " " + l.leaveYear() + ": "
                        + quantity(l.remaining()))
                .collect(Collectors.joining("\n")));
        v.put("loans.lines", c.loans().stream()
                .map(l -> l.loanNo() + " - " + l.loanType() + ": thu hồi kỳ này / recovered " + money(l.recovered())
                        + "; còn nợ / outstanding " + money(l.outstanding()))
                .collect(Collectors.joining("\n")));
        v.put("loans.outstanding", money(c.loanOutstanding()));
        return v;
    }

    /** "Tên / Name [- detail] [(tháng / month MM/yyyy)] [× qty]: amount", one per line. */
    static String lines(List<Line> lines) {
        return lines.stream().map(l -> {
            StringBuilder b = new StringBuilder(nz(l.nameVi()));
            if (l.nameEn() != null && !l.nameEn().equals(l.nameVi())) {
                b.append(" / ").append(l.nameEn());
            }
            if (l.detail() != null && !l.detail().isBlank()) {
                b.append(" - ").append(l.detail());
            }
            if (l.retroOf() != null) {
                b.append(" (tháng / month ").append(MONTH.format(l.retroOf())).append(')');
            }
            if (l.quantity() != null && l.quantity().signum() != 0) {
                b.append(" × ").append(quantity(l.quantity()));
            }
            return b.append(": ").append(money(l.amount())).toString();
        }).collect(Collectors.joining("\n"));
    }

    private static BigDecimal amount(Section s, String code) {
        return s == null ? BigDecimal.ZERO : s.lines().stream().filter(l -> code.equals(l.code()))
                .map(Line::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** VND: no decimals, '.' between thousands; null = "". */
    public static String money(BigDecimal v) {
        if (v == null) {
            return "";
        }
        DecimalFormat f = new DecimalFormat("#,##0", DecimalFormatSymbols.getInstance(Locale.ROOT));
        DecimalFormatSymbols sym = f.getDecimalFormatSymbols();
        sym.setGroupingSeparator('.');
        f.setDecimalFormatSymbols(sym);
        return f.format(v.setScale(0, RoundingMode.HALF_UP));
    }

    /** A quantity without trailing zeros, ',' as decimal separator ("26", "1,5"). */
    public static String quantity(BigDecimal v) {
        if (v == null) {
            return "";
        }
        BigDecimal s = v.stripTrailingZeros();
        return (s.scale() < 0 ? s.setScale(0) : s).toPlainString().replace('.', ',');
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
