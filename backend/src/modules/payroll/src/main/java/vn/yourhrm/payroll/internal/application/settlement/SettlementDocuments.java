package vn.yourhrm.payroll.internal.application.settlement;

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
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore;
import vn.yourhrm.payroll.internal.infra.settlement.SettlementStore;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;

/**
 * The final-settlement statement in Core's document service (US-PAY-087): the document type {@link #STATEMENT_DOC}
 * owned by {@code pay.final_settlement} (viewed with {@code pay.settlement.view}) and two tenant-editable templates,
 * Vietnamese and English.
 */
@Component
public class SettlementDocuments implements DocumentTypeCatalogue, DocumentOwnerResolver, DocumentTemplateCatalogue {

    public static final String OWNER = "pay.final_settlement";
    public static final String STATEMENT_DOC = "PAY_FINAL_SETTLEMENT";
    public static final String TEMPLATE_VI = "PAY_FINAL_SETTLEMENT_VI";
    public static final String TEMPLATE_EN = "PAY_FINAL_SETTLEMENT_EN";

    private static final Map<String, String[]> LABELS = Map.of(
            "LEAVE_PAYOUT", new String[] {"Thanh toán ngày phép chưa nghỉ", "Unused leave payout"},
            "LEAVE_RECOVERY", new String[] {"Thu hồi ngày phép nghỉ trước", "Recovery of leave taken in advance"},
            "NOTICE_PAY", new String[] {"Bồi thường thiếu ngày báo trước", "Notice compensation"},
            "NOTICE_PENALTY", new String[] {"Bồi thường vi phạm thời hạn báo trước", "Notice penalty"},
            "SEVERANCE_PAY", new String[] {"Trợ cấp thôi việc", "Severance allowance"},
            "JOB_LOSS_PAY", new String[] {"Trợ cấp mất việc làm", "Job-loss allowance"},
            "TRAINING_REFUND", new String[] {"Hoàn trả chi phí đào tạo", "Training cost refund"},
            "SETTLEMENT_DAMAGE", new String[] {"Bồi thường thiệt hại", "Damage compensation"},
            "SETTLEMENT_OTHER_DEDUCTION", new String[] {"Khấu trừ khác", "Other deduction"},
            "SETTLEMENT_OTHER_EARNING", new String[] {"Khoản chi khác", "Other payment"});

    static final List<MergeField> FIELDS = List.of(
            MergeField.text("employee.no", "Mã nhân viên", "Employee number", "NV001"),
            MergeField.text("employee.name", "Họ và tên", "Name", "Nguyễn Văn An"),
            MergeField.text("settlement.termination_date", "Ngày chấm dứt", "Termination date", "31/03/2027"),
            MergeField.text("settlement.deadline_date", "Hạn thanh toán", "Payment deadline", "20/04/2027"),
            MergeField.text("settlement.status", "Trạng thái", "Status", "CALCULATED"),
            MergeField.text("settlement.items", "Các khoản quyết toán", "Settlement items",
                    "Thanh toán ngày phép chưa nghỉ: 2.307.692"),
            MergeField.text("settlement.earnings", "Tổng các khoản chi", "Total payments", "2.307.692"),
            MergeField.text("settlement.deductions", "Tổng các khoản khấu trừ", "Total deductions", "0"),
            MergeField.text("settlement.severance", "Trợ cấp thôi việc", "Severance allowance", "0"));

    private final SettlementStore store;
    private final ProjectionStore projections;

    private final PayAccess access;

    SettlementDocuments(SettlementStore store, ProjectionStore projections, PayAccess access) {
        this.access = access;
        this.store = store;
        this.projections = projections;
    }

    static String label(String code, boolean vi) {
        String[] l = LABELS.get(code);
        return l == null ? code : l[vi ? 0 : 1];
    }

    @Override
    public String module() {
        return "pay";
    }

    @Override
    public List<DocumentTypeDefinition> documentTypes() {
        return List.of(new DocumentTypeDefinition(STATEMENT_DOC, "pay", OWNER, "Bảng quyết toán nghỉ việc",
                "Final settlement statement", "CONFIDENTIAL", "PAYROLL_RECORDS", PayrollPermissions.SETTLEMENT_VIEW,
                PayrollPermissions.SETTLEMENT_UPDATE, Set.of(), null));
    }

    @Override
    public List<DocumentTemplateDefinition> templates() {
        return List.of(
                new DocumentTemplateDefinition(TEMPLATE_VI, "pay", "REPORT", "Bảng quyết toán nghỉ việc",
                        "Final settlement statement (Vietnamese)", STATEMENT_DOC, FIELDS),
                new DocumentTemplateDefinition(TEMPLATE_EN, "pay", "REPORT", "Bảng quyết toán nghỉ việc (tiếng Anh)",
                        "Final settlement statement", STATEMENT_DOC, FIELDS));
    }

    @Override
    public Set<String> ownerEntityTypes() {
        return Set.of(OWNER);
    }

    @Override
    @PayTransactional(readOnly = true)
    public Optional<AuthorizationTarget> target(String ownerEntityType, UUID ownerEntityId) {
        return store.get(ownerEntityId, false).flatMap(s -> access.documentTarget(new AuthorizationTarget.Employee(
                s.employmentId(), s.legalEntityId(), projections.profile(s.employmentId())
                        .map(ProjectionStore.ProfileRow::orgUnitId).orElse(null), null),
                FinalSettlementService.window(s)));
    }
}
