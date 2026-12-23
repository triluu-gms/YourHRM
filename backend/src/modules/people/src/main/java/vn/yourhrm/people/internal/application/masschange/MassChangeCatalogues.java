package vn.yourhrm.people.internal.application.masschange;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import vn.yourhrm.shared.workflow.api.ApproverResolver;
import vn.yourhrm.shared.workflow.api.ProcessTypeCatalogue;
import vn.yourhrm.shared.workflow.api.ProcessTypeDefinition;
import vn.yourhrm.shared.workflow.api.StepTemplate;
import vn.yourhrm.shared.workflow.api.WorkflowAction;

/** Dev1 ppl-p2: the Core process type of a mass change (one approval for the whole batch, BR-PPL-036). */
@Configuration(proxyBeanMethods = false)
class MassChangeCatalogues {

    @Bean
    ProcessTypeCatalogue massChangeProcessTypes() {
        return new ProcessTypeCatalogue() {
            @Override
            public String module() {
                return "hr";
            }

            @Override
            public List<ProcessTypeDefinition> processTypes() {
                return List.of(new ProcessTypeDefinition(MassChangeService.PROCESS_TYPE, "Thay đổi hàng loạt",
                        "Mass change", Map.of("type", "object"), List.of("reasonCode"),
                        Set.of(WorkflowAction.RETURN, WorkflowAction.REQUEST_INFO), false, false,
                        List.of(new StepTemplate("hr", "Nhân sự phê duyệt", "HR approval",
                                ApproverResolver.of(ApproverResolver.Type.ROLE_IN_SCOPE, "roleCode", "HR_ADMIN"),
                                true))));
            }
        };
    }
}
