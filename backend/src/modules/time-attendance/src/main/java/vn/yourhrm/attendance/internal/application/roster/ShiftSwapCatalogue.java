package vn.yourhrm.attendance.internal.application.roster;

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
 * The approval of a shift swap by the shift lead (BR-ATT-019, ATT-P-11 {@code SHIFT_SWAP}), started once the colleague
 * accepted. Default step: the line manager of the requester's org unit; tenants change it in Core's designer (e.g. a
 * shift-lead role in scope).
 */
@Component
class ShiftSwapCatalogue implements ProcessTypeCatalogue {

    static final String PROCESS_SHIFT_SWAP = "att.SHIFT_SWAP";
    static final String SUBJECT = "att.shift_swap_request";

    @Override
    public String module() {
        return "att";
    }

    @Override
    public List<ProcessTypeDefinition> processTypes() {
        return List.of(new ProcessTypeDefinition(PROCESS_SHIFT_SWAP, "Đổi ca", "Shift swap",
                Map.of("type", "object", "properties", Map.of(
                        "requester", Map.of("type", "string"),
                        "partner", Map.of("type", "string"),
                        "requesterDate", Map.of("type", "string"),
                        "partnerDate", Map.of("type", "string"),
                        "requesterShift", Map.of("type", "string"),
                        "partnerShift", Map.of("type", "string"),
                        "reason", Map.of("type", "string"))),
                List.of(), Set.of(WorkflowAction.REQUEST_INFO), false, false,
                List.of(new StepTemplate("lead", "Trưởng ca duyệt", "Shift lead approval",
                        ApproverResolver.of(ApproverResolver.Type.LINE_MANAGER), true))));
    }
}
