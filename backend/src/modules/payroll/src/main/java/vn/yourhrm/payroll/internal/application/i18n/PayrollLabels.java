package vn.yourhrm.payroll.internal.application.i18n;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Component;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Vietnamese and English labels of payroll screens and outputs (US-PAY-114, NFR-PAY-011; decision P16-07): run, file
 * and journal statuses, component types, the columns of the GL journal file and the bank transfer description. The
 * language is the one asked for ({@code lang}), else the user's ({@link TenantContext#locale()}), else Vietnamese.
 * Every key has both languages (unit-tested).
 */
@Component
public class PayrollLabels {

    public static final String VI = "vi";
    public static final String EN = "en";

    /** The columns of the GL journal file, in file order (codes = the machine header). */
    public static final List<String> GL_COLUMNS = List.of("journal_no", "posting_date", "line_no", "account", "debit",
            "credit", "cost_centre_id", "org_unit_id", "component", "description");

    private static final Map<String, String[]> LABELS = new LinkedHashMap<>();

    static {
        // payroll run status
        put("run.status.DRAFT", "Nháp", "Draft");
        put("run.status.CALCULATED", "Đã tính", "Calculated");
        put("run.status.SUBMITTED", "Đã trình duyệt", "Submitted");
        put("run.status.APPROVED", "Đã duyệt", "Approved");
        put("run.status.PAID", "Đã chi trả", "Paid");
        put("run.status.CLOSED", "Đã khóa sổ", "Closed");
        put("run.status.REJECTED", "Bị từ chối", "Rejected");
        put("run.status.UNLOCKED", "Đã mở khóa", "Unlocked");
        put("run.status.REVERSED", "Đã đảo", "Reversed");
        put("run.status.CANCELLED", "Đã hủy", "Cancelled");
        // component type
        put("component.type.EARNING", "Thu nhập", "Earning");
        put("component.type.ALLOWANCE", "Phụ cấp", "Allowance");
        put("component.type.DEDUCTION", "Khấu trừ", "Deduction");
        put("component.type.EMPLOYER_CONTRIBUTION", "Doanh nghiệp đóng", "Employer contribution");
        put("component.type.INFORMATION", "Thông tin", "Information");
        // bank payment file / GL journal status
        put("bankfile.status.GENERATED", "Đã lập", "Generated");
        put("bankfile.status.SENT", "Đã gửi ngân hàng", "Sent to the bank");
        put("bankfile.status.CANCELLED", "Đã hủy", "Cancelled");
        put("gl.status.GENERATED", "Đã lập", "Generated");
        put("gl.status.EXPORTED", "Đã xuất sang kế toán", "Exported");
        put("gl.status.CANCELLED", "Đã hủy", "Cancelled");
        // GL journal file columns
        put("gl.column.journal_no", "Số bút toán", "Journal no.");
        put("gl.column.posting_date", "Ngày hạch toán", "Posting date");
        put("gl.column.line_no", "Dòng", "Line");
        put("gl.column.account", "Tài khoản", "Account");
        put("gl.column.debit", "Nợ", "Debit");
        put("gl.column.credit", "Có", "Credit");
        put("gl.column.cost_centre_id", "Trung tâm chi phí", "Cost centre");
        put("gl.column.org_unit_id", "Đơn vị", "Org unit");
        put("gl.column.component", "Thành phần lương", "Pay component");
        put("gl.column.description", "Diễn giải", "Description");
        // Dev1 pay-p2: only when the journal has allocated projects (BR-PAY-114)
        put("gl.column.project_code", "Mã dự án", "Project code"); // PAY-P2-07
        // outputs
        put("bankfile.description", "Lương tháng %s", "Salary for %s");
        put("currency.VND", "₫", "VND");
    }

    private static void put(String key, String vi, String en) {
        LABELS.put(key, new String[] {vi, en});
    }

    /** {@code vi} or {@code en}: the asked language, else the user's locale, else Vietnamese. */
    public String language(String asked) {
        String l = asked;
        if (l == null || l.isBlank()) {
            l = TenantContext.optional().map(TenantContext::locale).orElse(null);
        }
        return l != null && l.strip().toLowerCase(Locale.ROOT).startsWith(EN) ? EN : VI;
    }

    /** The label of {@code key} in {@code lang} ({@code vi} / {@code en}); the key itself when unknown. */
    public static String label(String key, String lang) {
        String[] v = LABELS.get(key);
        return v == null ? key : v[EN.equals(lang) ? 1 : 0];
    }

    /** Every label in {@code lang}, for the screens. */
    public static Map<String, String> all(String lang) {
        Map<String, String> out = new LinkedHashMap<>();
        LABELS.keySet().forEach(k -> out.put(k, label(k, lang)));
        return out;
    }

    /** The project column, appended when a journal has allocated projects (BR-PAY-114). */
    public static String glProjectColumn(String lang) {
        return lang == null ? "project_code" : label("gl.column.project_code", lang);
    }

    /** The column headers of the GL journal file for people, in {@code lang}. */
    public static List<String> glColumns(String lang) {
        return GL_COLUMNS.stream().map(c -> label("gl.column." + c, lang)).toList();
    }

    /** The transfer description of a salary payment ({@code Lương tháng 01/2027}). */
    public static String bankDescription(LocalDate periodMonth, String lang) {
        return label("bankfile.description", lang)
                .formatted(periodMonth.format(DateTimeFormatter.ofPattern("MM/yyyy")));
    }

    static Map<String, String[]> raw() {
        return LABELS;
    }
}
