package vn.yourhrm.shared.workflow.api;

import java.util.List;
import java.util.Objects;

/**
 * One step of a workflow definition (DDL {@code workflow_definition_version.steps}). Phase 1 runs sequential
 * single-approver steps; Phase 2 (BR-CORE-053) adds the step types of {@link StepType}, conditional skip, parallel
 * branches with a join and SLAs with reminders and a breach action (BR-CORE-057).
 *
 * @param stepKey        stable key, unique in the definition (branch steps included)
 * @param resolver       how the approvers are found; null only for {@link StepType#PARALLEL}
 * @param allowReturn    the approver may return the request to the requester or the previous step
 * @param stepType       null = {@link StepType#SINGLE} (several resolved users make a pool, as in Phase 1)
 * @param extraResolvers more approvers of the same step (union with {@code resolver}), e.g. ALL_OF HR + Finance
 * @param skipIf         the step is skipped when every condition holds (evaluated at submit)
 * @param branches       for PARALLEL: at least two branches, each a sequence of non-parallel steps; the step ends
 *                       (join) when every branch has ended
 * @param slaHours       working hours to act, on the requester's working calendar (null = no SLA)
 * @param reminderHours  reminders this many working hours after assignment (ascending, below {@code slaHours})
 * @param onBreach       what happens when the SLA is breached (null = {@link BreachAction#NONE})
 * @param permission     the permission code this step's approval exercises, overriding the process type's
 *                       {@link ProcessTypeDefinition#approvalPermission()} (segregation of duties, CORE-P2-16);
 *                       null = the process type's
 */
public record StepTemplate(String stepKey, String nameVi, String nameEn, ApproverResolver resolver,
        boolean allowReturn, StepType stepType, List<ApproverResolver> extraResolvers, List<StepCondition> skipIf,
        List<Branch> branches, Integer slaHours, List<Integer> reminderHours, BreachAction onBreach,
        String permission) {

    /** Step types (BR-CORE-053; DDL {@code workflow_task_type_ck}). */
    public enum StepType {
        /** One approver (a resolver yielding several users makes a pool: the first to act decides). */
        SINGLE,
        /** Every resolved approver gets a task; the first response decides the step. */
        ANY_OF,
        /** Every resolved approver must approve; one rejection rejects the request. */
        ALL_OF,
        /** Information only: tasks are created and the flow goes on at once; the reader acknowledges. */
        FYI,
        /** Parallel branches with a join. */
        PARALLEL
    }

    /** What the SLA job does with a task past its due time (BR-CORE-057). */
    public enum BreachAction {
        /** Reminder to the assignee and the breach is recorded (SLA report). */
        NONE,
        /** The task moves to the next manager above the assignee (else the legal entity's HR Admin). */
        ESCALATE,
        /** The task moves to the HR Admins covering the request. */
        REASSIGN,
        /** Approved by the system; only for process types that allow it. */
        AUTO_APPROVE,
        /** Rejected by the system. */
        AUTO_REJECT
    }

    /** A parallel branch: an ordered list of steps (SINGLE, ANY_OF, ALL_OF or FYI). */
    public record Branch(String branchKey, String nameVi, String nameEn, List<StepTemplate> steps) {

        public Branch {
            Objects.requireNonNull(branchKey, "branchKey");
            steps = steps == null ? List.of() : List.copyOf(steps);
        }
    }

    public StepTemplate {
        Objects.requireNonNull(stepKey, "stepKey");
        Objects.requireNonNull(nameVi, "nameVi");
        stepType = stepType == null ? StepType.SINGLE : stepType;
        if (stepType != StepType.PARALLEL) {
            Objects.requireNonNull(resolver, "resolver");
        }
        extraResolvers = extraResolvers == null ? List.of() : List.copyOf(extraResolvers);
        skipIf = skipIf == null ? List.of() : List.copyOf(skipIf);
        branches = branches == null ? List.of() : List.copyOf(branches);
        reminderHours = reminderHours == null ? List.of() : List.copyOf(reminderHours);
        onBreach = onBreach == null ? BreachAction.NONE : onBreach;
        if (permission != null && !ProcessTypeDefinition.PERMISSION.matcher(permission).matches()) {
            throw new IllegalArgumentException("Step " + stepKey + ": permission must look like pay.run.approve: "
                    + permission);
        }
    }

    /** A step without its own approval permission (the process type's applies). */
    public StepTemplate(String stepKey, String nameVi, String nameEn, ApproverResolver resolver, boolean allowReturn,
            StepType stepType, List<ApproverResolver> extraResolvers, List<StepCondition> skipIf,
            List<Branch> branches, Integer slaHours, List<Integer> reminderHours, BreachAction onBreach) {
        this(stepKey, nameVi, nameEn, resolver, allowReturn, stepType, extraResolvers, skipIf, branches, slaHours,
                reminderHours, onBreach, null);
    }

    /** The same step exercising {@code permission} (CORE-P2-16). */
    public StepTemplate withPermission(String permission) {
        return new StepTemplate(stepKey, nameVi, nameEn, resolver, allowReturn, stepType, extraResolvers, skipIf,
                branches, slaHours, reminderHours, onBreach, permission);
    }

    /** A Phase-1 step: sequential, single approver (or pool), no SLA. */
    public StepTemplate(String stepKey, String nameVi, String nameEn, ApproverResolver resolver, boolean allowReturn) {
        this(stepKey, nameVi, nameEn, resolver, allowReturn, StepType.SINGLE, null, null, null, null, null, null, null);
    }

    /** Every resolver of the step: {@code resolver} then {@code extraResolvers}. */
    public List<ApproverResolver> allResolvers() {
        if (resolver == null) {
            return extraResolvers;
        }
        return java.util.stream.Stream.concat(java.util.stream.Stream.of(resolver), extraResolvers.stream()).toList();
    }
}
