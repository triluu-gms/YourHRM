package vn.yourhrm.payroll.internal.application.payslip;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.DocumentOwnerResolver;
import vn.yourhrm.core.api.DocumentTemplateCatalogue;
import vn.yourhrm.core.api.DocumentTemplateDefinition;
import vn.yourhrm.core.api.DocumentTemplateDefinition.MergeField;
import vn.yourhrm.core.api.DocumentTypeCatalogue;
import vn.yourhrm.core.api.DocumentTypeDefinition;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.run.PayAccess;
import vn.yourhrm.payroll.internal.domain.payslip.PayslipFields;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.payslip.PayslipPrintStore;
import vn.yourhrm.payroll.internal.infra.payslip.PayslipStore;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;

/**
 * Payslip files in Core's document service (BR-PAY-100, US-PAY-093, decision P15-01):
 * <ul>
 *   <li>the document type {@link #PAYSLIP_DOC} owned by {@code pay.payslip} (viewed with {@code pay.payslip.view}, so
 *       the employee downloads their own with a SELF-scoped grant of it; generated with {@code pay.payslip.send}): the
 *       archived, unencrypted PDF/A of each payslip;</li>
 *   <li>the tenant-editable templates (purpose PAYSLIP): {@link #DEFAULT_TEMPLATE} and the alternatives
 *       {@link #TEMPLATES} a pay group may name in {@code payslip_template_code} (a template per pay group), all with
 *       the same merge fields {@link PayslipFields#KEYS};</li>
 *   <li>the owner resolver: a payslip resolves to the employment (data scope of the employee); a print batch
 *       (US-PAY-097) to its legal entity.</li>
 * </ul>
 */
@Component
public class PayslipDocuments implements DocumentTypeCatalogue, DocumentOwnerResolver, DocumentTemplateCatalogue {

    public static final String OWNER = "pay.payslip";
    public static final String PAYSLIP_DOC = "PAY_PAYSLIP";
    /** The password-protected copy attached to an e-mail (US-PAY-096): readable by the employee only. */
    public static final String EMAIL_DOC = "PAY_PAYSLIP_EMAIL";
    /** A print batch (US-PAY-097): the merged unencrypted payslips of a run and pay group, owned by the batch. */
    public static final String PRINT_DOC = "PAY_PAYSLIP_PRINT";
    public static final String PRINT_OWNER = "pay.payslip_print_batch";
    public static final String DEFAULT_TEMPLATE = "PAY_PAYSLIP";
    /** The template codes a pay group may choose; anything else falls back to {@link #DEFAULT_TEMPLATE}. */
    public static final List<String> TEMPLATES = List.of(DEFAULT_TEMPLATE, "PAY_PAYSLIP_2", "PAY_PAYSLIP_3",
            "PAY_PAYSLIP_4", "PAY_PAYSLIP_5");

    /** Labels and samples of the merge fields, in {@link PayslipFields#KEYS} order. */
    private static final Map<String, String[]> LABELS = Map.ofEntries(
            Map.entry("employee.no", new String[] {"Mã nhân viên", "Employee number", "NV0001"}),
            Map.entry("employee.name", new String[] {"Họ và tên", "Full name", "Nguyễn Văn An"}),
            Map.entry("period.month", new String[] {"Kỳ lương", "Pay period", "01/2027"}),
            Map.entry("period.pay_date", new String[] {"Ngày trả lương", "Pay date", "05/02/2027"}),
            Map.entry("run.no", new String[] {"Số bảng lương", "Payroll run", "VP-202701-REGULAR-1"}),
            Map.entry("paid_days", new String[] {"Số ngày công được trả lương", "Paid days", "26"}),
            Map.entry("earnings.lines", new String[] {"Các khoản thu nhập", "Earnings",
                    "Lương cơ bản theo ngày công / Base salary × 26: 20.000.000"}),
            Map.entry("earnings.total", new String[] {"Tổng thu nhập", "Total earnings", "20.000.000"}),
            Map.entry("allowances.lines", new String[] {"Các khoản phụ cấp", "Allowances",
                    "Phụ cấp ăn trưa / Meal allowance: 730.000"}),
            Map.entry("allowances.total", new String[] {"Tổng phụ cấp", "Total allowances", "730.000"}),
            Map.entry("overtime.lines", new String[] {"Chi tiết làm thêm giờ", "Overtime details",
                    "Tiền làm thêm giờ / Overtime pay - OT_WEEKDAY × 8: 1.442.308"}),
            Map.entry("overtime.total", new String[] {"Tổng tiền làm thêm giờ", "Total overtime", "1.442.308"}),
            Map.entry("retro.lines", new String[] {"Truy lĩnh / truy thu", "Retro pay / recoveries", ""}),
            Map.entry("retro.total", new String[] {"Tổng truy lĩnh / truy thu", "Total retro", "0"}),
            Map.entry("insurance.si", new String[] {"BHXH", "Social insurance", "1.600.000"}),
            Map.entry("insurance.hi", new String[] {"BHYT", "Health insurance", "300.000"}),
            Map.entry("insurance.ui", new String[] {"BHTN", "Unemployment insurance", "200.000"}),
            Map.entry("insurance.total", new String[] {"Tổng bảo hiểm bắt buộc", "Total insurance", "2.100.000"}),
            Map.entry("trade_union.dues", new String[] {"Đoàn phí công đoàn", "Trade union dues", "0"}),
            Map.entry("pit.amount", new String[] {"Thuế TNCN", "Personal income tax", "440.000"}),
            Map.entry("deductions.lines", new String[] {"Các khoản khấu trừ khác", "Other deductions", ""}),
            Map.entry("deductions.total", new String[] {"Tổng khấu trừ khác", "Total other deductions", "0"}),
            Map.entry("employer.lines", new String[] {"Người sử dụng lao động đóng", "Paid by the employer",
                    "BHXH NSDLĐ / Employer SI: 3.500.000"}),
            Map.entry("employer.kpcd", new String[] {"Kinh phí công đoàn (NSDLĐ)", "Union fund (employer)",
                    "400.000"}),
            Map.entry("employer.total", new String[] {"Tổng NSDLĐ đóng", "Total employer contributions",
                    "4.700.000"}),
            Map.entry("gross.amount", new String[] {"Tổng thu nhập (gross)", "Gross pay", "20.000.000"}),
            Map.entry("net.amount", new String[] {"Thực lĩnh", "Net pay", "17.460.000"}),
            Map.entry("ytd.gross", new String[] {"Lũy kế thu nhập từ đầu năm", "Gross year to date", "20.000.000"}),
            Map.entry("ytd.taxable", new String[] {"Lũy kế thu nhập chịu thuế", "Taxable income year to date",
                    "20.000.000"}),
            Map.entry("ytd.insurance", new String[] {"Lũy kế bảo hiểm bắt buộc", "Insurance year to date",
                    "2.100.000"}),
            Map.entry("ytd.pit", new String[] {"Lũy kế thuế TNCN", "PIT year to date", "440.000"}),
            Map.entry("ytd.net", new String[] {"Lũy kế thực lĩnh", "Net pay year to date", "17.460.000"}),
            Map.entry("leave.lines", new String[] {"Số ngày phép còn lại", "Leave balances", "Phép năm 2027: 11"}),
            Map.entry("loans.lines", new String[] {"Khoản vay / tạm ứng", "Loans and advances",
                    "LN-001 - LOAN: thu hồi kỳ này / recovered 1.000.000; còn nợ / outstanding 4.000.000"}),
            Map.entry("loans.outstanding", new String[] {"Tổng dư nợ vay", "Total loans outstanding",
                    "4.000.000"}));

    static final List<MergeField> FIELDS;

    static {
        List<MergeField> f = new ArrayList<>();
        for (String key : PayslipFields.KEYS) {
            String[] l = LABELS.get(key);
            f.add(MergeField.text(key, l[0], l[1], l[2]));
        }
        FIELDS = List.copyOf(f);
    }

    private final PayslipStore store;
    private final PayslipPrintStore prints;

    private final PayAccess access;

    PayslipDocuments(PayslipStore store, PayslipPrintStore prints, PayAccess access) {
        this.access = access;
        this.store = store;
        this.prints = prints;
    }

    /** The template of a pay group: its configured code when it is one of {@link #TEMPLATES}, else the default. */
    public static String template(String payGroupTemplateCode) {
        return payGroupTemplateCode != null && TEMPLATES.contains(payGroupTemplateCode) ? payGroupTemplateCode
                : DEFAULT_TEMPLATE;
    }

    @Override
    public String module() {
        return "pay";
    }

    @Override
    public List<DocumentTypeDefinition> documentTypes() {
        return List.of(new DocumentTypeDefinition(PAYSLIP_DOC, "pay", OWNER, "Phiếu lương", "Payslip",
                        "CONFIDENTIAL", "PAYROLL_RECORDS", PayrollPermissions.PAYSLIP_VIEW,
                        PayrollPermissions.PAYSLIP_SEND, Set.of(), null),
                new DocumentTypeDefinition(EMAIL_DOC, "pay", OWNER, "Phiếu lương gửi e-mail (có mật khẩu)",
                        "E-mailed payslip (password-protected)", "RESTRICTED", "PAYROLL_RECORDS",
                        PayrollPermissions.PAYSLIP_SEND, PayrollPermissions.PAYSLIP_SEND, Set.of(), null),
                new DocumentTypeDefinition(PRINT_DOC, "pay", PRINT_OWNER, "Tệp in phiếu lương", "Payslip print batch",
                        "CONFIDENTIAL", "PAYROLL_RECORDS", PayrollPermissions.PAYSLIP_PRINT,
                        PayrollPermissions.PAYSLIP_PRINT, Set.of(), null));
    }

    @Override
    public List<DocumentTemplateDefinition> templates() {
        List<DocumentTemplateDefinition> out = new ArrayList<>();
        for (int i = 0; i < TEMPLATES.size(); i++) {
            String suffix = i == 0 ? "" : " (mẫu " + (i + 1) + ")";
            String suffixEn = i == 0 ? "" : " (template " + (i + 1) + ")";
            out.add(new DocumentTemplateDefinition(TEMPLATES.get(i), "pay", "PAYSLIP", "Phiếu lương" + suffix,
                    "Payslip" + suffixEn, PAYSLIP_DOC, FIELDS));
        }
        return out;
    }

    @Override
    public Set<String> ownerEntityTypes() {
        return Set.of(OWNER, PRINT_OWNER);
    }

    @Override
    @PayTransactional(readOnly = true)
    public Optional<AuthorizationTarget> target(String ownerEntityType, UUID ownerEntityId) {
        if (PRINT_OWNER.equals(ownerEntityType)) {
            return prints.find(ownerEntityId).flatMap(b -> access.documentTarget(
                    new AuthorizationTarget.LegalEntity(b.legalEntityId()), null, b.payGroupId()));
        }
        // a confidential group's payslip: its named users and the employee only (BR-PAY-120, P19-03)
        return store.find(ownerEntityId, false).flatMap(p -> access.documentTarget(new AuthorizationTarget.Employee(
                p.employmentId(), p.legalEntityId(), p.orgUnitId(), null), p.employmentId(), p.payGroupId()));
    }
}
