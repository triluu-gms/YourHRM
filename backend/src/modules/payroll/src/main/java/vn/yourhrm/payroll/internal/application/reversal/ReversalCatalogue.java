package vn.yourhrm.payroll.internal.application.reversal;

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
 * The approval process type of the reversal of a paid run (BR-PAY-079, Payroll P2 Dev2), registered with Core next to
 * {@code PayrollProcessTypes}: one second-approval step (the tenant owner by default); the requester never decides.
 */
@Component
class ReversalCatalogue implements ProcessTypeCatalogue {

    static final String RUN_REVERSAL = "pay.RUN_REVERSAL";

    @Override
    public String module() {
        return "pay";
    }

    @Override
    public List<ProcessTypeDefinition> processTypes() {
        return List.of(new ProcessTypeDefinition(RUN_REVERSAL, "Đảo ngược bảng lương đã chi trả",
                "Reversal of a paid payroll run",
                Map.of("type", "object", "properties", Map.of(
                        "runNo", Map.of("type", "string"),
                        "period", Map.of("type", "string"),
                        "runType", Map.of("type", "string"),
                        "status", Map.of("type", "string"),
                        "reason", Map.of("type", "string"))),
                List.of("runType"), Set.of(WorkflowAction.REQUEST_INFO), false, false,
                List.of(new StepTemplate("second_approval", "Phê duyệt lần hai", "Second approval",
                        ApproverResolver.of(ApproverResolver.Type.ROLE_IN_SCOPE, "roleCode", "TENANT_OWNER"),
                        true))));
    }
}
