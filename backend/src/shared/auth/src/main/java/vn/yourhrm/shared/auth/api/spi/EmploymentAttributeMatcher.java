package vn.yourhrm.shared.auth.api.spi;

import java.time.LocalDate;
import java.util.Set;
import java.util.UUID;

/**
 * SPI for the custom-rule data scope (BR-CORE-032, scope {@code CUSTOM_RULE}; P2C Dev1): which employments match an
 * employee-category / grade rule on a date. The data (employment classification, assignment grade) is owned by People,
 * so People implements it; Core resolves the rule (grade range → grade ids) and calls it while it builds a user's
 * scope. Without an implementation a custom rule grants nothing (fail closed).
 */
public interface EmploymentAttributeMatcher {

    /**
     * Employments (not cancelled) whose employee category on {@code asOf} is one of {@code employeeCategoryCodes}
     * (empty = any) AND that hold an assignment line valid on {@code asOf} with a grade in {@code gradeIds}
     * (empty = any). At least one of the two sets is non-empty.
     */
    Set<UUID> matching(UUID tenantId, Set<String> employeeCategoryCodes, Set<UUID> gradeIds, LocalDate asOf);

    EmploymentAttributeMatcher NONE = new EmploymentAttributeMatcher() {
        @Override
        public Set<UUID> matching(UUID tenantId, Set<String> employeeCategoryCodes, Set<UUID> gradeIds,
                LocalDate asOf) {
            return Set.of();
        }

        @Override
        public String toString() {
            return "EmploymentAttributeMatcher.NONE (custom-rule scopes resolve to nothing)";
        }
    };
}
