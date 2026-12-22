package vn.yourhrm.recruitment.internal.plan;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.SettingCatalogue;
import vn.yourhrm.core.api.SettingDefinition;
import vn.yourhrm.shared.workflow.api.ApproverResolver;
import vn.yourhrm.shared.workflow.api.ProcessTypeCatalogue;
import vn.yourhrm.shared.workflow.api.ProcessTypeDefinition;
import vn.yourhrm.shared.workflow.api.StepTemplate;
import vn.yourhrm.shared.workflow.api.WorkflowAction;

/**
 * What the planning slice registers with Core (BRD 05 P11): the approval process types {@code REC_PLAN} and
 * {@code REC_REQUISITION} (codes {@code rec.PLAN}, {@code rec.REQUISITION}, the same mapping as {@code ATT_OT_REQUEST}
 * → {@code att.OT_REQUEST}) and the tenant settings of plans, requisitions and openings.
 *
 * <p>The vendor default chain is one step: the HR admins of the legal entity for a plan, the line manager of the org
 * unit for a requisition. Tenants route the extended chain (over plan / unplanned,
 * out-of-band salary, grade, org unit; BR-REC-009/010) through their own definition with conditions on the
 * {@link #REQUISITION_CONDITIONS} fields.
 */
@Component
public class PlanningCatalogues implements ProcessTypeCatalogue, SettingCatalogue {

    public static final String PROCESS_PLAN = "rec.PLAN";
    public static final String PROCESS_REQUISITION = "rec.REQUISITION";
    public static final String SUBJECT_PLAN = "rec.staffing_plan";
    public static final String SUBJECT_REQUISITION = "rec.requisition";

    /** Condition fields of {@code rec.REQUISITION} (BR-REC-009/010). {@code salaryMax} is never in the summary. */
    public static final List<String> REQUISITION_CONDITIONS = List.of("classification", "outOfBand", "gradeId",
            "orgUnitId", "legalEntityId", "salaryMax", "vacancies", "reason");
    /** A plan has no org unit, so its vendor default goes to the HR admins covering the legal entity. */
    public static final String PLAN_APPROVER_ROLE = "HR_ADMIN";
    public static final List<String> PLAN_CONDITIONS = List.of("legalEntityId", "totalPlannedHc", "lineCount");

    /** BR-REC-003: employer on-cost rate (fraction, e.g. 0.215) proposed on new plan lines; editable per line. */
    public static final String SETTING_ON_COST_RATE = "rec.plan_on_cost_rate";
    /** BR-REC-018: keywords that raise a non-discrimination warning before publishing (JSON array of strings). */
    public static final String SETTING_DISCRIMINATORY_KEYWORDS = "rec.discriminatory_keywords";
    /** BR-REC-015: notify the internal applicant's current manager (tenant policy). */
    public static final String SETTING_NOTIFY_INTERNAL_MANAGER = "rec.internal_applicant_notify_manager";

    /**
     * Default keyword list (Labour Code 2019 Art. 8, Employment Law 2025 [verify-legal]): a warning only, never a
     * block, so false positives cost nothing but a click. Tenants replace it through the setting.
     */
    public static final List<String> DEFAULT_KEYWORDS = List.of("chỉ tuyển nam", "chỉ tuyển nữ", "giới tính nam",
            "giới tính nữ", "ưu tiên nam", "ưu tiên nữ", "dưới 25 tuổi", "dưới 30 tuổi", "dưới 35 tuổi",
            "không quá 30 tuổi", "không quá 35 tuổi", "ngoại hình", "chưa lập gia đình", "chưa kết hôn", "độc thân",
            "không mang thai", "chưa có con", "tôn giáo", "dân tộc kinh", "không khuyết tật", "hiv", "công đoàn",
            "male only", "female only", "men only", "women only", "under 30", "under 35", "young", "unmarried",
            "single", "not pregnant", "no children", "religion", "ethnicity", "no disability", "able-bodied");

    @Override
    public String module() {
        return "rec";
    }

    @Override
    public List<ProcessTypeDefinition> processTypes() {
        Set<WorkflowAction> actions = Set.of(WorkflowAction.RETURN, WorkflowAction.REQUEST_INFO,
                WorkflowAction.FORWARD);
        return List.of(
                new ProcessTypeDefinition(PROCESS_PLAN, "Kế hoạch nhân sự", "Staffing plan",
                        Map.of("type", "object", "properties", Map.of(
                                "planCode", Map.of("type", "string"),
                                "planName", Map.of("type", "string"),
                                "planVersion", Map.of("type", "integer"),
                                "periodStart", Map.of("type", "string"),
                                "periodEnd", Map.of("type", "string"),
                                "lineCount", Map.of("type", "integer"),
                                "totalPlannedHc", Map.of("type", "integer"),
                                "changeReason", Map.of("type", "string"))),
                        PLAN_CONDITIONS, actions, false, false,
                        List.of(new StepTemplate("hr", "Nhân sự (HR Admin của pháp nhân)", "HR admin of the legal entity",
                                ApproverResolver.of(ApproverResolver.Type.ROLE_IN_SCOPE, "roleCode", PLAN_APPROVER_ROLE),
                                true))),
                new ProcessTypeDefinition(PROCESS_REQUISITION, "Yêu cầu tuyển dụng", "Job requisition",
                        Map.of("type", "object", "properties", Map.of(
                                "code", Map.of("type", "string"),
                                "jobTitle", Map.of("type", "string"),
                                "orgUnit", Map.of("type", "string"),
                                "vacancies", Map.of("type", "integer"),
                                "reason", Map.of("type", "string"),
                                "classification", Map.of("type", "string"),
                                "outOfBand", Map.of("type", "boolean"),
                                "outOfBandJustification", Map.of("type", "string"),
                                "targetStartDate", Map.of("type", "string"))),
                        REQUISITION_CONDITIONS, actions, false, false,
                        List.of(new StepTemplate("manager", "Quản lý trực tiếp", "Line manager",
                                ApproverResolver.of(ApproverResolver.Type.LINE_MANAGER), true))));
    }

    @Override
    public List<SettingDefinition> settings() {
        Set<String> levels = Set.of("TENANT", "LEGAL_ENTITY");
        return List.of(
                new SettingDefinition(SETTING_ON_COST_RATE, "DECIMAL", List.of(), 0, levels, true, false,
                        "Tỷ lệ chi phí người sử dụng lao động (BHXH/BHYT/BHTN...) cộng vào ngân sách kế hoạch nhân sự,"
                                + " dạng thập phân (0,215 = 21,5%)",
                        "Employer on-cost rate (SI/HI/UI ...) added to the staffing plan budget, as a fraction"),
                new SettingDefinition(SETTING_DISCRIMINATORY_KEYWORDS, "JSON", List.of(), DEFAULT_KEYWORDS,
                        Set.of("TENANT"), false, false,
                        "Từ khóa cảnh báo phân biệt đối xử trong tin tuyển dụng (giới tính, tuổi, hôn nhân, tôn giáo...)",
                        "Keywords that raise a non-discrimination warning in job postings"),
                new SettingDefinition(SETTING_NOTIFY_INTERNAL_MANAGER, "BOOL", List.of(), false, levels, false, false,
                        "Thông báo cho quản lý hiện tại khi nhân viên ứng tuyển nội bộ",
                        "Notify the current manager when an employee applies internally"));
    }
}
