package vn.yourhrm.payroll.internal.application.pit;

import java.util.List;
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
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore;
import vn.yourhrm.payroll.internal.infra.pit.PitCertificateStore;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;

/**
 * PIT withholding certificate files in Core's document service (BR-PAY-059, US-PAY-082/098): the document type
 * {@link #CERTIFICATE_DOC} owned by {@code pay.pit_certificate} (viewed with {@code pay.pit.view}, so the employee's
 * own certificate is downloadable with a SELF-scoped grant of it; generated with {@code pay.pit.declaration}), its
 * owner resolver (an employee's certificate resolves to the employment, a casual payee's to the legal entity) and the
 * tenant-editable template {@link #TEMPLATE} (purpose CERTIFICATE) rendering the UNSIGNED PDF.
 */
@Component
public class PitDocuments implements DocumentTypeCatalogue, DocumentOwnerResolver, DocumentTemplateCatalogue {

    public static final String OWNER = "pay.pit_certificate";
    public static final String CERTIFICATE_DOC = "PAY_PIT_CERTIFICATE";
    public static final String TEMPLATE = "PAY_PIT_CERTIFICATE";

    static final List<MergeField> FIELDS = List.of(
            MergeField.text("cert.template_code", "Mẫu số", "Template code", "CTT56"),
            MergeField.text("cert.symbol", "Ký hiệu", "Symbol", "AB/2027/E"),
            MergeField.text("cert.no", "Số chứng từ", "Certificate number", "0000001"),
            MergeField.text("cert.issue_date", "Ngày lập", "Issue date", "15/01/2028"),
            MergeField.text("cert.signature_note", "Trạng thái ký", "Signature status",
                    "Chưa ký số / Unsigned"),
            MergeField.text("cert.replaces", "Thay thế chứng từ", "Replaces certificate", ""),
            MergeField.text("recipient.full_name", "Họ và tên người nộp thuế", "Taxpayer's name", "Nguyễn Văn An"),
            MergeField.text("recipient.tax_code", "Mã số thuế", "Tax code", "001090012345"),
            MergeField.text("recipient.id_no", "Số CCCD / hộ chiếu", "ID / passport number", "001090012345"),
            MergeField.text("recipient.nationality", "Quốc tịch", "Nationality", "VN"),
            MergeField.text("recipient.residency_vi", "Cá nhân cư trú / không cư trú", "Residency", "Cư trú"),
            MergeField.text("income.kind_vi", "Khoản thu nhập", "Income", "Tiền lương, tiền công"),
            MergeField.text("income.from_month", "Từ tháng", "From month", "01/2027"),
            MergeField.text("income.to_month", "Đến tháng", "To month", "12/2027"),
            MergeField.text("income.year", "Năm", "Year", "2027"),
            MergeField.text("income.taxable", "Tổng thu nhập chịu thuế", "Taxable income", "240.000.000"),
            MergeField.text("income.insurance", "Bảo hiểm bắt buộc", "Compulsory insurance", "25.200.000"),
            MergeField.text("income.pit_withheld", "Số thuế đã khấu trừ", "Tax withheld", "7.800.000"),
            MergeField.text("income.received", "Thu nhập còn được nhận", "Income received", "232.200.000"));

    private final PitCertificateStore store;
    private final ProjectionStore projections;

    private final PayAccess access;

    PitDocuments(PitCertificateStore store, ProjectionStore projections, PayAccess access) {
        this.access = access;
        this.store = store;
        this.projections = projections;
    }

    @Override
    public String module() {
        return "pay";
    }

    @Override
    public List<DocumentTypeDefinition> documentTypes() {
        return List.of(new DocumentTypeDefinition(CERTIFICATE_DOC, "pay", OWNER, "Chứng từ khấu trừ thuế TNCN",
                "PIT withholding certificate", "CONFIDENTIAL", "PAYROLL_RECORDS", PayrollPermissions.PIT_VIEW,
                PayrollPermissions.PIT_DECLARATION, Set.of(), null));
    }

    @Override
    public List<DocumentTemplateDefinition> templates() {
        return List.of(new DocumentTemplateDefinition(TEMPLATE, "pay", "CERTIFICATE", "Chứng từ khấu trừ thuế TNCN",
                "PIT withholding certificate", CERTIFICATE_DOC, FIELDS));
    }

    @Override
    public Set<String> ownerEntityTypes() {
        return Set.of(OWNER);
    }

    @Override
    @PayTransactional(readOnly = true)
    public Optional<AuthorizationTarget> target(String ownerEntityType, UUID ownerEntityId) {
        return store.find(ownerEntityId, false).flatMap(c -> c.employmentId() == null
                ? Optional.<AuthorizationTarget>of(new AuthorizationTarget.LegalEntity(c.legalEntityId()))
                : access.documentTarget(new AuthorizationTarget.Employee(c.employmentId(), c.legalEntityId(),
                        projections.profile(c.employmentId()).map(ProjectionStore.ProfileRow::orgUnitId)
                                .orElse(null), null), PitCertificateService.window(c)));
    }
}
