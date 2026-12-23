package vn.yourhrm.people.internal.application.expense;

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
 * What the expense stream registers with Core (BR-PPL-111): approval of a cash advance and of an expense claim by the
 * line manager. A finance step can be added per tenant in Core's workflow configuration.
 */
@Component
public class ExpenseCatalogues implements ProcessTypeCatalogue {

    public static final String PROCESS_ADVANCE = "hr.CASH_ADVANCE";
    public static final String PROCESS_CLAIM = "hr.EXPENSE_CLAIM";
    public static final String SUBJECT_ADVANCE = "hr.cash_advance";
    public static final String SUBJECT_CLAIM = "hr.expense_claim";

    @Override
    public String module() {
        return "hr";
    }

    @Override
    public List<ProcessTypeDefinition> processTypes() {
        StepTemplate manager = new StepTemplate("manager", "Quản lý trực tiếp", "Line manager",
                ApproverResolver.of(ApproverResolver.Type.LINE_MANAGER), false);
        return List.of(
                new ProcessTypeDefinition(PROCESS_ADVANCE, "Đề nghị tạm ứng", "Cash advance request",
                        SummarySchemas.aboutEmployee(Map.of(
                                "advanceNo", Map.of("type", "string"),
                                "purpose", Map.of("type", "string"),
                                "amount", Map.of("type", "string"),
                                "currencyCode", Map.of("type", "string"),
                                "settleByDate", Map.of("type", "string"))),
                        List.of("amount"), Set.of(WorkflowAction.REQUEST_INFO), false, false, List.of(manager)),
                new ProcessTypeDefinition(PROCESS_CLAIM, "Đề nghị thanh toán chi phí", "Expense claim",
                        SummarySchemas.aboutEmployee(Map.of(
                                "claimNo", Map.of("type", "string"),
                                "title", Map.of("type", "string"),
                                "totalAmount", Map.of("type", "string"),
                                "currencyCode", Map.of("type", "string"),
                                "overLimitLines", Map.of("type", "integer"),
                                "advanceNo", Map.of("type", "string"))),
                        List.of("amount", "overLimit"), Set.of(WorkflowAction.REQUEST_INFO), false, false,
                        List.of(manager)));
    }
}
