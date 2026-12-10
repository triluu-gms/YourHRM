package vn.yourhrm.saas.internal.application;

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
 * Approval process types of SaaS Platform registered with Core (BR-CORE-050). {@code saas.LEGAL_PARAM_OVERRIDE}
 * approves a tenant's set of legal parameter overrides before it takes effect (US-SAAS-034); the vendor default is
 * one step by the tenant owner until the tenant defines its own flow.
 */
@Component
public class SaasProcessTypes implements ProcessTypeCatalogue {

    public static final String LEGAL_PARAM_OVERRIDE = "saas.LEGAL_PARAM_OVERRIDE";
    /** The tenant approves a platform operator's support grant request (BR-SAAS-033, US-SAAS-016). */
    public static final String SUPPORT_GRANT = "saas.SUPPORT_GRANT";

    @Override
    public String module() {
        return "saas";
    }

    @Override
    public List<ProcessTypeDefinition> processTypes() {
        return List.of(new ProcessTypeDefinition(LEGAL_PARAM_OVERRIDE, "Phê duyệt ghi đè tham số pháp lý",
                "Legal parameter override approval",
                Map.of("type", "object", "properties", Map.of(
                        "overrideVersion", Map.of("type", "integer"),
                        "lineCount", Map.of("type", "integer"),
                        "keys", Map.of("type", "string"))),
                List.of(), Set.of(WorkflowAction.RETURN, WorkflowAction.REQUEST_INFO), false, false,
                List.of(new StepTemplate("owner_approve", "Chủ sở hữu tenant phê duyệt", "Tenant owner approval",
                        ApproverResolver.of(ApproverResolver.Type.ROLE_IN_SCOPE, "roleCode", "TENANT_OWNER"),
                        true))),
                new ProcessTypeDefinition(SUPPORT_GRANT, "Phê duyệt quyền truy cập hỗ trợ của nhà vận hành",
                        "Platform support access approval",
                        Map.of("type", "object", "properties", Map.of(
                                "operatorName", Map.of("type", "string"),
                                "ticketRef", Map.of("type", "string"),
                                "modules", Map.of("type", "string"),
                                "accessMode", Map.of("type", "string"),
                                "includesSensitive", Map.of("type", "boolean"),
                                "hours", Map.of("type", "integer"),
                                "reason", Map.of("type", "string"))),
                        List.of(), Set.of(), false, false,
                        List.of(new StepTemplate("owner_approve", "Chủ sở hữu tenant phê duyệt",
                                "Tenant owner approval",
                                ApproverResolver.of(ApproverResolver.Type.ROLE_IN_SCOPE, "roleCode", "TENANT_OWNER"),
                                false))));
    }
}
