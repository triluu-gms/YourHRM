package vn.yourhrm.people.internal.application.documents;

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
import vn.yourhrm.core.api.SettingCatalogue;
import vn.yourhrm.core.api.SettingDefinition;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.profile.ProfileCatalogues;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.workflow.api.ApproverResolver;
import vn.yourhrm.shared.workflow.api.ProcessTypeCatalogue;
import vn.yourhrm.shared.workflow.api.ProcessTypeDefinition;
import vn.yourhrm.shared.workflow.api.StepTemplate;
import vn.yourhrm.shared.workflow.api.SummarySchemas;
import vn.yourhrm.shared.workflow.api.WorkflowAction;

/**
 * What the phase-2 documents stream registers with Core (Dev2 ppl-p2): the repository and letter document types
 * with their owner resolver, the four bilingual letter templates (purpose LETTER, BR-PPL-132; tenants upload and
 * version them in Core, BR-PPL-131), the letter approval {@code hr.LETTER_REQUEST}, the e-signature and letter
 * settings (notifications: {@link DocumentNotificationTemplates}).
 */
@Component
public class DocumentCatalogues implements DocumentTypeCatalogue, DocumentOwnerResolver, DocumentTemplateCatalogue,
        ProcessTypeCatalogue, SettingCatalogue {

    /** Merge fields every letter template may use. */
    public static final List<MergeField> LETTER_FIELDS = List.of(
            MergeField.text("letter.date", "Ngày lập", "Date", "22/12/2026"),
            MergeField.text("letter.purpose", "Mục đích", "Purpose", "Bổ sung hồ sơ vay vốn"),
            MergeField.text("letter.addressee", "Kính gửi", "Addressee", "Ngân hàng TMCP A"),
            MergeField.text("employee.full_name", "Họ và tên", "Full name", "Nguyễn Thị Ánh"),
            MergeField.text("employee.latin_name", "Tên không dấu", "Name (Latin)", "NGUYEN THI ANH"),
            MergeField.text("employee.no", "Mã nhân viên", "Employee number", "NV00012"),
            MergeField.text("employee.birth_date", "Ngày sinh", "Date of birth", "17/05/1990"),
            MergeField.text("employee.gender_vi", "Giới tính", "Gender (VI)", "Nữ"),
            MergeField.text("employee.gender_en", "Giới tính (EN)", "Gender (EN)", "Female"),
            MergeField.text("employment.hire_date", "Ngày vào làm", "Hire date", "01/01/2020"),
            MergeField.text("employment.end_date", "Ngày nghỉ việc", "End date", ""),
            MergeField.text("employment.status_vi", "Tình trạng làm việc", "Status (VI)", "Đang làm việc"),
            MergeField.text("employment.status_en", "Tình trạng làm việc (EN)", "Status (EN)", "Currently employed"),
            MergeField.text("job.title_vi", "Chức danh", "Job title (VI)", "Kỹ sư phần mềm"),
            MergeField.text("job.title_en", "Chức danh (EN)", "Job title (EN)", "Software engineer"),
            MergeField.text("contract.type_vi", "Loại hợp đồng", "Contract type (VI)", "HĐLĐ không xác định thời hạn"),
            MergeField.text("contract.type_en", "Loại hợp đồng (EN)", "Contract type (EN)", "Indefinite-term contract"),
            MergeField.text("experience.history_vi", "Quá trình công tác", "Work history (VI)",
                    "01/01/2020 - 31/12/2022: Kỹ sư phần mềm"),
            MergeField.text("experience.history_en", "Quá trình công tác (EN)", "Work history (EN)",
                    "01/01/2020 - 31/12/2022: Software engineer"),
            MergeField.text("income.months", "Số tháng thu nhập", "Income months", "6"),
            MergeField.text("income.period", "Kỳ thu nhập", "Income period", "06/2026 - 11/2026"),
            MergeField.text("income.average_gross", "Thu nhập bình quân tháng (gộp)", "Average monthly gross",
                    "25.000.000"),
            MergeField.text("income.average_net", "Thu nhập bình quân tháng (thực nhận)", "Average monthly net",
                    "21.500.000"),
            MergeField.text("income.table", "Bảng thu nhập theo tháng", "Monthly income table",
                    "11/2026: 25.000.000 / 21.500.000"),
            MergeField.text("income.currency", "Đơn vị tiền tệ", "Currency", "VND"),
            MergeField.text("signatory.name", "Người ký", "Signatory", "Lê Văn Giám"),
            MergeField.text("signatory.title", "Chức vụ người ký", "Signatory title", "Giám đốc nhân sự"));

    private static final Map<String, String[]> LETTER_NAMES = Map.of(
            "EMPLOYMENT_CONFIRMATION", new String[] {"Giấy xác nhận công tác", "Employment confirmation"},
            "INCOME_CONFIRMATION", new String[] {"Giấy xác nhận thu nhập", "Income confirmation"},
            "VISA_SUPPORT", new String[] {"Thư hỗ trợ xin thị thực", "Visa support letter"},
            "WORK_EXPERIENCE", new String[] {"Giấy xác nhận kinh nghiệm làm việc", "Work experience certificate"});

    private final HrDb db;
    private final ProfileCatalogues profile;

    public DocumentCatalogues(HrDb db, ProfileCatalogues profile) {
        this.db = db;
        this.profile = profile;
    }

    public static String[] letterName(String type) {
        return LETTER_NAMES.getOrDefault(type, new String[] {type, type});
    }

    @Override
    public String module() {
        return "hr";
    }

    @Override
    public List<DocumentTypeDefinition> documentTypes() {
        return List.of(
                new DocumentTypeDefinition(DocumentKeys.DOC_EMPLOYEE, "hr", DocumentKeys.OWNER_EMPLOYEE_DOCUMENT,
                        "Tài liệu hồ sơ nhân viên", "Employee file document", "CONFIDENTIAL", "EMPLOYEE_FILE",
                        PeoplePermissions.EMPLOYEE_DOCUMENT_VIEW, PeoplePermissions.EMPLOYEE_DOCUMENT_MANAGE, Set.of(),
                        null),
                new DocumentTypeDefinition(DocumentKeys.DOC_LETTER, "hr", DocumentKeys.OWNER_LETTER,
                        "Văn bản nhân sự theo yêu cầu", "HR letter", "CONFIDENTIAL", "EMPLOYEE_FILE",
                        PeoplePermissions.LETTER_VIEW, PeoplePermissions.LETTER_ISSUE, Set.of("application/pdf"),
                        null));
    }

    @Override
    public Set<String> ownerEntityTypes() {
        return Set.of(DocumentKeys.OWNER_EMPLOYEE_DOCUMENT, DocumentKeys.OWNER_LETTER);
    }

    @Override
    @HrTransactional(readOnly = true)
    public Optional<AuthorizationTarget> target(String ownerEntityType, UUID ownerEntityId) {
        UUID tenant = TenantContext.current().tenantId();
        Optional<UUID> person = switch (ownerEntityType) {
            case DocumentKeys.OWNER_EMPLOYEE_DOCUMENT -> Optional.of(ownerEntityId);
            case DocumentKeys.OWNER_LETTER -> db.jdbc()
                    .sql("select person_id from hr.letter_request where tenant_id = :t and id = :id")
                    .param("t", tenant).param("id", ownerEntityId).query(UUID.class).optional();
            default -> Optional.empty();
        };
        return person.map(p -> profile.personTarget(tenant, p));
    }

    @Override
    public List<DocumentTemplateDefinition> templates() {
        List<DocumentTemplateDefinition> list = new ArrayList<>();
        for (String type : DocumentKeys.LETTER_TYPES) {
            String[] name = letterName(type);
            list.add(new DocumentTemplateDefinition(DocumentKeys.TEMPLATE_PREFIX + type, "hr", "LETTER", name[0],
                    name[1], DocumentKeys.DOC_LETTER, LETTER_FIELDS));
        }
        return list;
    }

    @Override
    public List<ProcessTypeDefinition> processTypes() {
        return List.of(new ProcessTypeDefinition(DocumentKeys.PROCESS_LETTER, "Yêu cầu văn bản nhân sự",
                "HR letter request",
                SummarySchemas.aboutEmployee(Map.of(
                        "letterType", Map.of("type", "string", "enum", DocumentKeys.LETTER_TYPES),
                        "language", Map.of("type", "string", "enum", List.of("VI", "EN")),
                        "incomeMonths", Map.of("type", "integer"),
                        "channel", Map.of("type", "string", "enum", List.of("ESS", "HR")))),
                List.of("letterType"), Set.of(WorkflowAction.RETURN, WorkflowAction.REQUEST_INFO), false, false,
                List.of(new StepTemplate("hr", "Nhân sự duyệt", "HR approval",
                        ApproverResolver.of(ApproverResolver.Type.ROLE_IN_SCOPE, "roleCode", "HR_ADMIN"), true))));
    }

    @Override
    public List<SettingDefinition> settings() {
        return List.of(
                new SettingDefinition(DocumentKeys.SETTING_ESIGN_EXPIRY_DAYS, "INT", List.of(), 14,
                        Set.of("TENANT", "LEGAL_ENTITY"), false, false,
                        "Số ngày chờ ký điện tử trước khi phong bì hết hạn",
                        "Days an e-signature envelope stays open"),
                new SettingDefinition(DocumentKeys.SETTING_NATIONAL_PLATFORM, "BOOL", List.of(), false,
                        Set.of("TENANT", "LEGAL_ENTITY"), false, false,
                        "Đăng ký hợp đồng lao động điện tử đã ký lên nền tảng quốc gia",
                        "Register signed e-labour contracts on the national platform"),
                new SettingDefinition(RetentionPurgeService.SETTING_OPTIONAL_MONTHS, "INT", List.of(), 0,
                        Set.of("TENANT"), false, false,
                        "Số tháng sau nghỉ việc thì xóa dữ liệu tùy chọn (0 = tắt)",
                        "Months after separation before optional personal data is cleared (0 = off)"),
                new SettingDefinition(DocumentKeys.SETTING_LETTER_DIRECT_TYPES, "JSON", List.of(), List.of(),
                        Set.of("TENANT"), false, false,
                        "Loại văn bản nhân sự cấp ngay không cần duyệt",
                        "HR letter types issued without approval"));
    }
}
