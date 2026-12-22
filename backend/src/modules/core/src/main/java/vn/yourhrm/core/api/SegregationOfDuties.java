package vn.yourhrm.core.api;

import java.util.List;
import java.util.UUID;

/**
 * Segregation-of-duties rules of the tenant (BR-CORE-037, {@code core.sod_rule}).
 *
 * <ul>
 *   <li>PERMISSION_PAIR rules are enforced by Core when a role is granted (direct grant, approved grant request) and
 *       reported by the conflict report;</li>
 *   <li>SAME_ACTOR rules say that the user who did A on an object may not do B on the same object (e.g. maker of a
 *       payroll run vs approver). The module or the workflow engine asks {@link #checkSameActor} before the second
 *       action.</li>
 * </ul>
 */
public interface SegregationOfDuties {

    /**
     * Whether {@code laterActor} may do {@code laterPermission} on an object on which {@code earlierActor} did
     * {@code earlierPermission}. Only ACTIVE SAME_ACTOR rules (optionally limited to {@code processTypeCode}) count.
     */
    SameActorCheck checkSameActor(String processTypeCode, String earlierPermission, UUID earlierActor,
            String laterPermission, UUID laterActor);

    /** ACTIVE SAME_ACTOR rules of a process type (the workflow engine excludes such actors from the approvers). */
    List<Rule> sameActorRules(String processTypeCode);

    /** @param violations the rules that apply; {@code blocked} when one of them is BLOCK */
    record SameActorCheck(boolean blocked, List<Rule> violations) {
    }

    record Rule(String code, String name, String ruleType, String permissionA, String permissionB,
            String processTypeCode, String enforcement) {
    }
}
