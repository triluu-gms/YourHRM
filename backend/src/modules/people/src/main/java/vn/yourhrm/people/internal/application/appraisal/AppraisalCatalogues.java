package vn.yourhrm.people.internal.application.appraisal;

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

/** What the appraisal stream registers with Core: the approval of an employee's goals by the line manager (P6). */
@Component
public class AppraisalCatalogues implements ProcessTypeCatalogue {

    public static final String PROCESS_GOALS = "hr.APPRAISAL_GOALS";
    public static final String SUBJECT_TYPE = "hr.appraisal";

    @Override
    public String module() {
        return "hr";
    }

    @Override
    public List<ProcessTypeDefinition> processTypes() {
        return List.of(new ProcessTypeDefinition(PROCESS_GOALS, "Phê duyệt mục tiêu đánh giá",
                "Appraisal goal approval",
                SummarySchemas.aboutEmployee(Map.of(
                        "cycleCode", Map.of("type", "string"),
                        "goalCount", Map.of("type", "integer"))),
                List.of(), Set.of(WorkflowAction.RETURN, WorkflowAction.REQUEST_INFO), false, false,
                List.of(new StepTemplate("manager", "Quản lý trực tiếp", "Line manager",
                        ApproverResolver.of(ApproverResolver.Type.LINE_MANAGER), true))));
    }
}
