package vn.yourhrm.core.internal.application;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.NotificationTemplateCatalogue;
import vn.yourhrm.core.api.NotificationTemplateDefinition;
import vn.yourhrm.core.api.NotificationTemplateDefinition.Placeholder;
import vn.yourhrm.core.api.NotificationTemplateDefinition.Placeholder.Kind;
import vn.yourhrm.core.api.SettingCatalogue;
import vn.yourhrm.core.api.SettingDefinition;
import vn.yourhrm.shared.workflow.api.ApproverResolver;
import vn.yourhrm.shared.workflow.api.ProcessTypeCatalogue;
import vn.yourhrm.shared.workflow.api.ProcessTypeDefinition;
import vn.yourhrm.shared.workflow.api.StepTemplate;
import vn.yourhrm.shared.workflow.api.WorkflowAction;

/**
 * What the organisation / position slice of Core (Dev1 core-p2, BR-CORE-013..016, 022..024) registers: the settings
 * {@code core.position_control} (BR-CORE-023) and {@code core.org_change_mode} (BR-CORE-013 note), the approval
 * process type {@code core.REORG} (BRD {@code CORE_REORG}, P-02 step 4) and the reorg notifications.
 *
 * <p>The vendor default chain of {@code core.REORG} is one step: the tenant owners (company leadership); tenants that
 * want HR director + CEO publish their own definition (conditions on {@link #REORG_CONDITIONS}).
 */
@Component
public class PositionCatalogues implements SettingCatalogue, ProcessTypeCatalogue, NotificationTemplateCatalogue {

    /** BR-CORE-023: OFF (job titles only), SOFT (warn), STRICT (every assignment needs a vacant position). */
    public static final String POSITION_CONTROL = "core.position_control";
    public static final List<String> POSITION_CONTROL_MODES = List.of("OFF", "SOFT", "STRICT");
    /** BR-CORE-013: DIRECT (P1 edits), PACKAGE (packages only), PACKAGE_EXCEPT_RENAME (simple renames stay direct). */
    public static final String ORG_CHANGE_MODE = "core.org_change_mode";

    public static final String PROCESS_REORG = "core.REORG";
    public static final String SUBJECT_REORG = "core.reorg_package";
    public static final String REORG_APPROVER_ROLE = "TENANT_OWNER";
    public static final List<String> REORG_CONDITIONS = List.of("legalEntityId", "retro", "changeCount",
            "affectedEmployees", "hasDissolution");

    /** A package was activated (to its creator and the HR admins of the affected legal entities). */
    public static final String REORG_ACTIVATED = "core.ReorgActivated";
    /** BR-CORE-015: a retroactive package was activated; payroll / T&amp;A periods from the date are affected. */
    public static final String REORG_RETRO_ACTIVATED = "core.ReorgRetroActivated";
    /** The package's approval was decided (approved and scheduled, or rejected). */
    public static final String REORG_DECIDED = "core.ReorgDecided";
    /** CORE-P2-08: an approved staffing plan produced a headcount change proposal (to the LE's HR admins). */
    public static final String HEADCOUNT_PROPOSAL_RECEIVED = "core.HeadcountProposalReceived";

    @Override
    public String module() {
        return "core";
    }

    @Override
    public List<SettingDefinition> settings() {
        return List.of(
                new SettingDefinition(POSITION_CONTROL, "ENUM", POSITION_CONTROL_MODES, "OFF",
                        Set.of("TENANT", "LEGAL_ENTITY"), false, false,
                        "Kiểm soát vị trí khi phân công (OFF: chỉ chức danh, SOFT: cảnh báo, STRICT: cần vị trí trống)",
                        "Position control on assignment (OFF: job titles only, SOFT: warn, STRICT: a vacant position is required)"),
                new SettingDefinition(ORG_CHANGE_MODE, "ENUM", List.of("DIRECT", "PACKAGE", "PACKAGE_EXCEPT_RENAME"),
                        "DIRECT", Set.of("TENANT"), false, false,
                        "Cách thay đổi cơ cấu tổ chức (DIRECT: sửa trực tiếp, PACKAGE: qua gói tái cơ cấu, PACKAGE_EXCEPT_RENAME: gói trừ đổi tên)",
                        "How the org structure changes (DIRECT edits, PACKAGE only, PACKAGE except simple renames)"));
    }

    @Override
    public List<ProcessTypeDefinition> processTypes() {
        return List.of(new ProcessTypeDefinition(PROCESS_REORG, "Tái cơ cấu tổ chức", "Reorganisation",
                Map.of("type", "object", "properties", Map.of(
                        "code", Map.of("type", "string"),
                        "name", Map.of("type", "string"),
                        "effectiveDate", Map.of("type", "string"),
                        "retro", Map.of("type", "boolean"),
                        "changeCount", Map.of("type", "integer"),
                        "affectedUnits", Map.of("type", "integer"),
                        "affectedEmployees", Map.of("type", "integer"),
                        "affectedPositions", Map.of("type", "integer"),
                        "openRequisitions", Map.of("type", "integer"))),
                REORG_CONDITIONS, Set.of(WorkflowAction.RETURN, WorkflowAction.REQUEST_INFO, WorkflowAction.FORWARD),
                false, false,
                List.of(new StepTemplate("leadership", "Ban lãnh đạo (chủ sở hữu tenant)", "Company leadership",
                        ApproverResolver.of(ApproverResolver.Type.ROLE_IN_SCOPE, "roleCode", REORG_APPROVER_ROLE),
                        true))).withSelfApproval());
    }

    @Override
    public List<NotificationTemplateDefinition> templates() {
        List<NotificationTemplateDefinition> out = new ArrayList<>();
        List<Placeholder> pkg = List.of(new Placeholder("code", Kind.TEXT), new Placeholder("name", Kind.TEXT),
                new Placeholder("effectiveDate", Kind.DATE));
        add(out, REORG_ACTIVATED, pkg,
                "Tái cơ cấu {{code}} đã có hiệu lực", "Gói tái cơ cấu {{code}} ({{name}}) có hiệu lực từ {{effectiveDate}}.",
                "Xem gói: {{deepLink}}",
                "Reorganisation {{code}} activated", "Reorganisation package {{code}} ({{name}}) is effective from {{effectiveDate}}.",
                "View the package: {{deepLink}}");
        List<Placeholder> retroPkg = new ArrayList<>(pkg);
        retroPkg.add(new Placeholder("affectedThrough", Kind.DATE));
        add(out, REORG_RETRO_ACTIVATED, retroPkg,
                "Tái cơ cấu hồi tố {{code}} từ {{effectiveDate}}",
                "Gói tái cơ cấu {{code}} ({{name}}) có hiệu lực hồi tố từ {{effectiveDate}}: chấm công và bảng lương các kỳ từ {{effectiveDate}} đến {{affectedThrough}} cần tính lại.",
                "Xem gói: {{deepLink}}",
                "Retroactive reorganisation {{code}} from {{effectiveDate}}",
                "Reorganisation package {{code}} ({{name}}) applies retroactively from {{effectiveDate}}: attendance and payroll periods from {{effectiveDate}} through {{affectedThrough}} need reprocessing.",
                "View the package: {{deepLink}}");
        List<Placeholder> decided = List.of(new Placeholder("code", Kind.TEXT), new Placeholder("name", Kind.TEXT),
                new Placeholder("outcome", Kind.TEXT));
        add(out, REORG_DECIDED, decided,
                "Gói tái cơ cấu {{code}}: {{outcome}}", "Gói tái cơ cấu {{code}} ({{name}}): {{outcome}}.",
                "Xem gói: {{deepLink}}",
                "Reorganisation {{code}}: {{outcome}}", "Reorganisation package {{code}} ({{name}}): {{outcome}}.",
                "View the package: {{deepLink}}");
        List<Placeholder> proposal = List.of(new Placeholder("planCode", Kind.TEXT),
                new Placeholder("planVersion", Kind.NUMBER), new Placeholder("effectiveDate", Kind.DATE),
                new Placeholder("lineCount", Kind.NUMBER));
        add(out, HEADCOUNT_PROPOSAL_RECEIVED, proposal,
                "Đề xuất thay đổi định biên từ kế hoạch {{planCode}}",
                "Kế hoạch nhân sự {{planCode}} (phiên bản {{planVersion}}) đã được duyệt: {{lineCount}} dòng định biên đề xuất có hiệu lực từ {{effectiveDate}}, chờ xem xét và áp dụng.",
                "Xem đề xuất: {{deepLink}}",
                "Headcount proposal from plan {{planCode}}",
                "Staffing plan {{planCode}} (version {{planVersion}}) was approved: {{lineCount}} proposed FTE budget lines from {{effectiveDate}} await review.",
                "View the proposal: {{deepLink}}");
        return out;
    }

    private static void add(List<NotificationTemplateDefinition> out, String event, List<Placeholder> placeholders,
            String subjectVi, String bodyVi, String linkVi, String subjectEn, String bodyEn, String linkEn) {
        out.add(new NotificationTemplateDefinition(event, "WORKFLOW", true, "IN_APP", "vi-VN", subjectVi, bodyVi, "TEXT",
                placeholders, false));
        out.add(new NotificationTemplateDefinition(event, "WORKFLOW", true, "IN_APP", "en-US", subjectEn, bodyEn, "TEXT",
                placeholders, false));
        out.add(new NotificationTemplateDefinition(event, "WORKFLOW", true, "EMAIL", "vi-VN", subjectVi,
                bodyVi + "\n\n" + linkVi, "TEXT", placeholders, false));
        out.add(new NotificationTemplateDefinition(event, "WORKFLOW", true, "EMAIL", "en-US", subjectEn,
                bodyEn + "\n\n" + linkEn, "TEXT", placeholders, false));
    }
}
