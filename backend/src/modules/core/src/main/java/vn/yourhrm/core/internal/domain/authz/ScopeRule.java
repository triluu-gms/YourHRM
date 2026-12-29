package vn.yourhrm.core.internal.domain.authz;

import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/**
 * The custom rule of a {@code CUSTOM_RULE} role assignment (BR-CORE-032, P2C Dev1; {@code role_assignment.scope_rule}):
 * the employments whose employee category is one of {@code employeeCategoryCodes} (empty = any) and whose grade lies in
 * {@code [gradeMinRank, gradeMaxRank]} of the grade structure {@code gradeStructureId} on the evaluation date (no
 * structure = any grade; a missing bound = open). At least one condition is required.
 */
public record ScopeRule(Set<String> employeeCategoryCodes, UUID gradeStructureId, Integer gradeMinRank,
        Integer gradeMaxRank) {

    public ScopeRule {
        employeeCategoryCodes = employeeCategoryCodes == null ? Set.of()
                : Set.copyOf(new TreeSet<>(employeeCategoryCodes));
        if (gradeStructureId == null && (gradeMinRank != null || gradeMaxRank != null)) {
            throw new IllegalArgumentException("A grade range needs its grade structure");
        }
        if (gradeMinRank != null && gradeMaxRank != null && gradeMinRank > gradeMaxRank) {
            throw new IllegalArgumentException("gradeMinRank must not exceed gradeMaxRank");
        }
        if (employeeCategoryCodes.isEmpty() && gradeStructureId == null) {
            throw new IllegalArgumentException("A custom rule needs employee categories or a grade range");
        }
    }

    public boolean hasGradeCondition() {
        return gradeStructureId != null;
    }
}
