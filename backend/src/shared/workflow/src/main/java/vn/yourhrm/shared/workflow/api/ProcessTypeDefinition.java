package vn.yourhrm.shared.workflow.api;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * A process type a module registers at deploy (BR-CORE-050, US-CORE-050; global table {@code core.process_type}).
 *
 * @param code            {@code <module>.<NAME>}, e.g. {@code att.LEAVE_REQUEST}
 * @param summarySchema   JSON schema of the request summary shown to approvers (no P3 values, no salary amounts
 *                        unless the type is payroll-scoped)
 * @param conditionFields request fields definitions may use in their conditions
 * @param allowedActions  actions allowed on this type's tasks (APPROVE / REJECT / WITHDRAW / COMMENT are always on)
 * @param defaultSteps    the vendor-seeded definition (US-CORE-051): every tenant without a definition of its own
 *                        gets it on the first submit
 * @param allowSelfApproval when a step resolves to the requester among its approvers, the engine approves that
 *                        step at once as the requester ({@code SELF_APPROVE} in the trail and an audit event) instead
 *                        of excluding them (decisions CORE-P2-01/02: Tenant Owner requests of {@code core.REORG} and
 *                        {@code core.ROLE_GRANT}). Off by default: a requester never approves their own request.
 * @param approvalPermission the permission code an approval step of this type exercises (e.g. {@code pay.run.approve})
 *                        for segregation of duties (BR-CORE-037, CORE-P2-16): a step may override it
 *                        ({@link StepTemplate#permission()}); the engine keeps out of a step every approver who, on an
 *                        earlier step of the same request, exercised a permission that a SAME_ACTOR rule (BLOCK) bars
 *                        from being combined with this step's. {@code null} (the default) = no SoD check.
 */
public record ProcessTypeDefinition(String code, String nameVi, String nameEn, Map<String, Object> summarySchema,
        List<String> conditionFields, Set<WorkflowAction> allowedActions, boolean allowsAutoApprove,
        boolean requiresStepUp, List<StepTemplate> defaultSteps, boolean allowSelfApproval,
        String approvalPermission) {

    private static final Pattern CODE = Pattern.compile("^[a-z]+\\.[A-Z][A-Z0-9_]*$");
    /** Shape of a permission code (DDL {@code core.permission}). */
    static final Pattern PERMISSION = Pattern.compile("^[a-z]+(\\.[a-z0-9_]+)+$");

    public ProcessTypeDefinition {
        Objects.requireNonNull(code, "code");
        if (!CODE.matcher(code).matches()) {
            throw new IllegalArgumentException("Process type code must look like att.LEAVE_REQUEST: " + code);
        }
        summarySchema = summarySchema == null ? Map.of() : Map.copyOf(summarySchema);
        conditionFields = conditionFields == null ? List.of() : List.copyOf(conditionFields);
        allowedActions = allowedActions == null ? Set.of() : Set.copyOf(allowedActions);
        defaultSteps = defaultSteps == null ? List.of() : List.copyOf(defaultSteps);
        if (approvalPermission != null && !PERMISSION.matcher(approvalPermission).matches()) {
            throw new IllegalArgumentException("Approval permission must look like pay.run.approve: "
                    + approvalPermission);
        }
    }

    /** Phase-2 shape before CORE-P2-16: no approval permission (no SoD check in the engine). */
    public ProcessTypeDefinition(String code, String nameVi, String nameEn, Map<String, Object> summarySchema,
            List<String> conditionFields, Set<WorkflowAction> allowedActions, boolean allowsAutoApprove,
            boolean requiresStepUp, List<StepTemplate> defaultSteps, boolean allowSelfApproval) {
        this(code, nameVi, nameEn, summarySchema, conditionFields, allowedActions, allowsAutoApprove, requiresStepUp,
                defaultSteps, allowSelfApproval, null);
    }

    /** Phase-1 shape: no self-approval. */
    public ProcessTypeDefinition(String code, String nameVi, String nameEn, Map<String, Object> summarySchema,
            List<String> conditionFields, Set<WorkflowAction> allowedActions, boolean allowsAutoApprove,
            boolean requiresStepUp, List<StepTemplate> defaultSteps) {
        this(code, nameVi, nameEn, summarySchema, conditionFields, allowedActions, allowsAutoApprove, requiresStepUp,
                defaultSteps, false);
    }

    /** The same process type with self-approval on (CORE-P2-01/02). */
    public ProcessTypeDefinition withSelfApproval() {
        return new ProcessTypeDefinition(code, nameVi, nameEn, summarySchema, conditionFields, allowedActions,
                allowsAutoApprove, requiresStepUp, defaultSteps, true, approvalPermission);
    }

    /** The same process type whose approval steps exercise {@code permission} (CORE-P2-16). */
    public ProcessTypeDefinition withApprovalPermission(String permission) {
        return new ProcessTypeDefinition(code, nameVi, nameEn, summarySchema, conditionFields, allowedActions,
                allowsAutoApprove, requiresStepUp, defaultSteps, allowSelfApproval, permission);
    }

    public String module() {
        return code.substring(0, code.indexOf('.'));
    }
}
