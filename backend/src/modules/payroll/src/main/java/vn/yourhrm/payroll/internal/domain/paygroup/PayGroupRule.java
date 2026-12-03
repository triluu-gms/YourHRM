package vn.yourhrm.payroll.internal.domain.paygroup;

import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * A default pay-group assignment rule (BR-PAY-085, US-PAY-021): legal entity plus optional worker category, employee
 * category (P8-01) and workplace location; NULL criteria match anything. Among the ACTIVE rules in force on a date the
 * lowest {@code priority} that matches wins. Two rules of a legal entity with the same priority, overlapping validity
 * and criteria that can match one employment are ambiguous and rejected (P6-01 applied to pay-group rules): rule
 * resolution never needs a tie-breaker.
 *
 * @param validTo exclusive, null = open
 */
public record PayGroupRule(UUID id, UUID payGroupId, UUID legalEntityId, String workerCategoryCode,
        String employeeCategoryCode, UUID locationId, int priority, LocalDate validFrom, LocalDate validTo,
        String status) {

    /** What a rule is matched against: the employment's facts on a date. */
    public record Facts(UUID legalEntityId, String workerCategoryCode, String employeeCategoryCode,
            UUID locationId) {
    }

    public PayGroupRule {
        workerCategoryCode = code(workerCategoryCode);
        employeeCategoryCode = code(employeeCategoryCode);
        status = status == null ? "ACTIVE" : status.strip().toUpperCase(Locale.ROOT);
        if (payGroupId == null || legalEntityId == null) {
            throw ApiException.unprocessable("pay-group-required", "The pay group is required");
        }
        if (validFrom == null) {
            throw ApiException.unprocessable("valid-from-required", "The date the rule applies from is required");
        }
        if (validTo != null && !validTo.isAfter(validFrom)) {
            throw ApiException.unprocessable("invalid-period", "The rule must end after it starts");
        }
        if (priority < 0 || priority > Short.MAX_VALUE) {
            throw ApiException.unprocessable("invalid-priority", "The priority is between 0 and 32767");
        }
        if (!"ACTIVE".equals(status) && !"INACTIVE".equals(status)) {
            throw ApiException.unprocessable("invalid-status", "The status is ACTIVE or INACTIVE");
        }
    }

    private static String code(String c) {
        return c == null || c.isBlank() ? null : c.strip().toUpperCase(Locale.ROOT);
    }

    public boolean inForce(LocalDate d) {
        return "ACTIVE".equals(status) && !d.isBefore(validFrom) && (validTo == null || d.isBefore(validTo));
    }

    public boolean matches(Facts f) {
        return legalEntityId.equals(f.legalEntityId())
                && (workerCategoryCode == null || workerCategoryCode.equalsIgnoreCase(nz(f.workerCategoryCode())))
                && (employeeCategoryCode == null
                        || employeeCategoryCode.equalsIgnoreCase(nz(f.employeeCategoryCode())))
                && (locationId == null || locationId.equals(f.locationId()));
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    /** Both ACTIVE, same legal entity and priority, overlapping validity, criteria that can match one employment. */
    public boolean ambiguousWith(PayGroupRule o) {
        return !Objects.equals(id, o.id) && "ACTIVE".equals(status) && "ACTIVE".equals(o.status)
                && legalEntityId.equals(o.legalEntityId) && priority == o.priority
                && (validTo == null || validTo.isAfter(o.validFrom))
                && (o.validTo == null || o.validTo.isAfter(validFrom))
                && compatible(workerCategoryCode, o.workerCategoryCode)
                && compatible(employeeCategoryCode, o.employeeCategoryCode)
                && compatible(locationId, o.locationId);
    }

    private static boolean compatible(Object a, Object b) {
        return a == null || b == null || a.equals(b);
    }

    /** The rule that assigns an employment with {@code facts} on {@code date}: lowest priority among the matches. */
    public static Optional<PayGroupRule> resolve(List<PayGroupRule> rules, Facts facts, LocalDate date) {
        return rules.stream().filter(r -> r.inForce(date) && r.matches(facts))
                .min(Comparator.comparingInt(PayGroupRule::priority));
    }
}
