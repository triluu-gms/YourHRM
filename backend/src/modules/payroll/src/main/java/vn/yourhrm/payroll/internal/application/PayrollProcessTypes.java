package vn.yourhrm.payroll.internal.application;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;
import vn.yourhrm.shared.workflow.api.ApproverResolver;
import vn.yourhrm.shared.workflow.api.ProcessTypeCatalogue;
import vn.yourhrm.shared.workflow.api.ProcessTypeDefinition;
import vn.yourhrm.shared.workflow.api.StepTemplate;
import vn.yourhrm.shared.workflow.api.WorkflowAction;

/**
 * The approval process types of Payroll registered with Core (BR-CORE-050, IF-PAY-C-04). {@code pay.RUN_APPROVAL} is
 * the approval of a payroll run (BR-PAY-070/071/084). A pay group names the tenant's definition its runs go through
 * (its approval flow, US-PAY-018); without one, Core's matching picks the definition, and the vendor default
 * (C&amp;B review, then the tenant owner) applies until the tenant defines its own.
 */
@Component
public class PayrollProcessTypes implements ProcessTypeCatalogue {

    public static final String RUN_APPROVAL = "pay.RUN_APPROVAL";

    @Override
    public String module() {
        return "pay";
    }

    @Override
    public List<ProcessTypeDefinition> processTypes() {
        return List.of(new ProcessTypeDefinition(RUN_APPROVAL, "Phê duyệt bảng lương", "Payroll run approval",
                Map.of("type", "object", "properties", Map.of(
                        "payGroupCode", Map.of("type", "string"),
                        "period", Map.of("type", "string"),
                        "runType", Map.of("type", "string"),
                        "headcount", Map.of("type", "integer"),
                        "totalNet", Map.of("type", "number"))),
                List.of("payGroupCode", "runType", "approvalFlowCode"),
                Set.of(WorkflowAction.RETURN, WorkflowAction.REQUEST_INFO), false, false,
                List.of(new StepTemplate("cb_review", "C&B kiểm tra", "C&B review",
                                ApproverResolver.of(ApproverResolver.Type.ROLE_IN_SCOPE, "roleCode", "HR_ADMIN"), true),
                        new StepTemplate("approve", "Phê duyệt", "Approval",
                                ApproverResolver.of(ApproverResolver.Type.ROLE_IN_SCOPE, "roleCode", "TENANT_OWNER"),
                                true))));
    }
}
