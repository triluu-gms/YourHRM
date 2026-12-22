package vn.yourhrm.people.internal.application.training;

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

/** What the training stream registers with Core: approval of a self-enrolment by the line manager (BR-PPL-100). */
@Component
public class TrainingCatalogues implements ProcessTypeCatalogue {

    public static final String PROCESS_ENROLMENT = "hr.TRAINING_ENROLMENT";
    public static final String SUBJECT_TYPE = "hr.training_enrolment";

    @Override
    public String module() {
        return "hr";
    }

    @Override
    public List<ProcessTypeDefinition> processTypes() {
        return List.of(new ProcessTypeDefinition(PROCESS_ENROLMENT, "Đăng ký khóa đào tạo", "Training enrolment",
                SummarySchemas.aboutEmployee(Map.of(
                        "sessionCode", Map.of("type", "string"),
                        "courseName", Map.of("type", "string"),
                        "startDate", Map.of("type", "string"))),
                List.of(), Set.of(WorkflowAction.REQUEST_INFO), false, false,
                List.of(new StepTemplate("manager", "Quản lý trực tiếp", "Line manager",
                        ApproverResolver.of(ApproverResolver.Type.LINE_MANAGER), false))));
    }
}
