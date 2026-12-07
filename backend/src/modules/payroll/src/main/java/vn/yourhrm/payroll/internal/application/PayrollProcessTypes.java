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
    /** Approval of an employee loan or advance before it is recovered through payroll (BR-PAY-091, US-PAY-089). */
    public static final String LOAN_APPROVAL = "pay.LOAN_APPROVAL";

    /** The second approval of an unlock of an APPROVED run (BR-PAY-071, US-PAY-039); the requester never decides. */
    public static final String RUN_UNLOCK = "pay.RUN_UNLOCK";

    @Override
    public String module() {
        return "pay";
    }

    @Override
    public List<ProcessTypeDefinition> processTypes() {
        return List.of(new ProcessTypeDefinition(RUN_APPROVAL, "Phê duyệt bảng lương", "Payroll run approval",
                Map.of("type", "object", "properties", Map.ofEntries(
                        Map.entry("subjectLabel", Map.of("type", "string")),
                        Map.entry("payGroupCode", Map.of("type", "string")),
                        Map.entry("payGroupName", Map.of("type", "string")),
                        Map.entry("legalEntityCode", Map.of("type", "string")),
                        Map.entry("runNo", Map.of("type", "string")),
                        Map.entry("period", Map.of("type", "string")),
                        Map.entry("periodLabel", Map.of("type", "string")),
                        Map.entry("runType", Map.of("type", "string")),
                        Map.entry("headcount", Map.of("type", "integer")),
                        Map.entry("totalNet", Map.of("type", "number")))),
                List.of("payGroupCode", "runType", "approvalFlowCode"),
                Set.of(WorkflowAction.RETURN, WorkflowAction.REQUEST_INFO), false, false,
                List.of(new StepTemplate("cb_review", "C&B kiểm tra", "C&B review",
                                ApproverResolver.of(ApproverResolver.Type.ROLE_IN_SCOPE, "roleCode", "HR_ADMIN"), true),
                        new StepTemplate("approve", "Phê duyệt", "Approval",
                                ApproverResolver.of(ApproverResolver.Type.ROLE_IN_SCOPE, "roleCode", "TENANT_OWNER"),
                                true))),
                new ProcessTypeDefinition(LOAN_APPROVAL, "Phê duyệt khoản vay / tạm ứng", "Loan / advance approval",
                        Map.of("type", "object", "properties", Map.of(
                                "loanNo", Map.of("type", "string"),
                                "loanType", Map.of("type", "string"),
                                "employeeNo", Map.of("type", "string"),
                                "principal", Map.of("type", "number"),
                                "installments", Map.of("type", "integer"),
                                "startMonth", Map.of("type", "string"))),
                        List.of("loanType"), Set.of(WorkflowAction.RETURN, WorkflowAction.REQUEST_INFO), false, false,
                        List.of(new StepTemplate("cb_approve", "C&B phê duyệt", "C&B approval",
                                ApproverResolver.of(ApproverResolver.Type.ROLE_IN_SCOPE, "roleCode", "HR_ADMIN"),
                                true))),
                new ProcessTypeDefinition(RUN_UNLOCK, "Mở khóa bảng lương đã duyệt", "Unlock of an approved payroll run",
                        Map.of("type", "object", "properties", Map.of(
                                "runNo", Map.of("type", "string"),
                                "period", Map.of("type", "string"),
                                "runType", Map.of("type", "string"),
                                "reason", Map.of("type", "string"))),
                        List.of("runType"), Set.of(WorkflowAction.REQUEST_INFO), false, false,
                        List.of(new StepTemplate("second_approval", "Phê duyệt lần hai", "Second approval",
                                ApproverResolver.of(ApproverResolver.Type.ROLE_IN_SCOPE, "roleCode", "TENANT_OWNER"),
                                true))));
    }
}
