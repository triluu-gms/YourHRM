package vn.yourhrm.attendance.internal.application.trip;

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
 * The approval processes of business trips ({@code att.BUSINESS_TRIP}) and work from home ({@code att.WFH}),
 * ATT-P-11, BR-ATT-070. Default: the line manager; tenants add steps in Core's workflow designer.
 */
@Component
public class TripCatalogues implements ProcessTypeCatalogue {

    public static final String PROCESS_TRIP = "att.BUSINESS_TRIP";
    public static final String PROCESS_WFH = "att.WFH";
    public static final String SUBJECT_TRIP = "att.business_trip";
    public static final String SUBJECT_WFH = "att.remote_work_request";

    @Override
    public String module() {
        return "att";
    }

    @Override
    public List<ProcessTypeDefinition> processTypes() {
        StepTemplate manager = new StepTemplate("manager", "Quản lý duyệt", "Manager approval",
                ApproverResolver.of(ApproverResolver.Type.LINE_MANAGER), true);
        return List.of(
                new ProcessTypeDefinition(PROCESS_TRIP, "Công tác", "Business trip",
                        SummarySchemas.aboutEmployee(Map.of(
                                "startDate", Map.of("type", "string"),
                                "endDate", Map.of("type", "string"),
                                "startPart", Map.of("type", "string"),
                                "endPart", Map.of("type", "string"),
                                "durationDays", Map.of("type", "number"),
                                "destination", Map.of("type", "string"),
                                "overseas", Map.of("type", "boolean"),
                                "countryCode", Map.of("type", "string"),
                                "purpose", Map.of("type", "string"),
                                "projectCode", Map.of("type", "string"))),
                        List.of("overseas", "durationDays"), Set.of(WorkflowAction.RETURN, WorkflowAction.REQUEST_INFO),
                        false, false, List.of(manager)),
                new ProcessTypeDefinition(PROCESS_WFH, "Làm việc tại nhà", "Work from home",
                        SummarySchemas.aboutEmployee(Map.of(
                                "startDate", Map.of("type", "string"),
                                "endDate", Map.of("type", "string"),
                                "startPart", Map.of("type", "string"),
                                "endPart", Map.of("type", "string"),
                                "durationDays", Map.of("type", "number"),
                                "reason", Map.of("type", "string"))),
                        List.of("durationDays"), Set.of(WorkflowAction.RETURN, WorkflowAction.REQUEST_INFO), false,
                        false, List.of(manager)));
    }
}
