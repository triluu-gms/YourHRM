package vn.yourhrm.people.internal.application.discipline;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;
import vn.yourhrm.shared.workflow.api.ApproverResolver;
import vn.yourhrm.shared.workflow.api.ProcessTypeCatalogue;
import vn.yourhrm.shared.workflow.api.ProcessTypeDefinition;
import vn.yourhrm.shared.workflow.api.StepTemplate;
import vn.yourhrm.shared.workflow.api.SummarySchemas;
import vn.yourhrm.shared.workflow.api.WorkflowAction;

/**
 * Core workflow process types of the discipline / liability / reward stream (BR-PPL-080, 083, 085). The default chain
 * is one HR_ADMIN step in scope; the tenant adds the director / legal representative in Core's workflow settings. The
 * request summary carries codes and dates only: never the description of the violation, and never an amount (pay
 * data is P2 and approvers open the case under their own masking); amounts travel only as routing conditions.
 */
@Component
public class DisciplineCatalogues implements ProcessTypeCatalogue {

    public static final String PROCESS_DISCIPLINE = "hr.DISCIPLINE";
    public static final String SUBJECT_DISCIPLINE = "hr.discipline_case";
    public static final String PROCESS_LIABILITY = "hr.MATERIAL_LIABILITY";
    public static final String SUBJECT_LIABILITY = "hr.liability_case";
    public static final String PROCESS_REWARD = "hr.REWARD";
    public static final String SUBJECT_REWARD = "hr.reward";

    @Override
    public String module() {
        return "hr";
    }

    @Override
    public List<ProcessTypeDefinition> processTypes() {
        return List.of(
                type(PROCESS_DISCIPLINE, "Quyết định kỷ luật lao động", "Labour discipline decision",
                        Map.of("sanctionCode", Map.of("type", "string"),
                                "violationDate", Map.of("type", "string"),
                                "decisionDate", Map.of("type", "string"),
                                "sanctionMonths", Map.of("type", "integer")),
                        List.of("sanctionCode")),
                type(PROCESS_LIABILITY, "Quyết định bồi thường trách nhiệm vật chất", "Material liability decision",
                        Map.of("instalmentCount", Map.of("type", "integer"),
                                "firstPayMonth", Map.of("type", "string"),
                                "capWarning", Map.of("type", "boolean")),
                        List.of("instalmentCount")),
                type(PROCESS_REWARD, "Quyết định khen thưởng", "Reward decision",
                        Map.of("rewardType", Map.of("type", "string"),
                                "rewardLevel", Map.of("type", "string"),
                                "targetPayMonth", Map.of("type", "string")),
                        List.of("rewardType")));
    }

    private static ProcessTypeDefinition type(String code, String vi, String en, Map<String, Object> props,
            List<String> conditions) {
        return new ProcessTypeDefinition(code, vi, en, SummarySchemas.aboutEmployee(props), conditions,
                Set.of(WorkflowAction.RETURN, WorkflowAction.REQUEST_INFO), false, false,
                List.of(new StepTemplate("hr", "Nhân sự duyệt", "HR approval",
                        ApproverResolver.of(ApproverResolver.Type.ROLE_IN_SCOPE, "roleCode", "HR_ADMIN"), true)));
    }
}
