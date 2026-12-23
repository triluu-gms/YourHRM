package vn.yourhrm.people.api;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * {@code people.SeniorityRecognised} (Dev1 ppl-p2, BR-PPL-005): HR chose how a rehired employee's seniority counts.
 * {@code mode} NEW (from the new hire date), RECOGNISE_PRIOR (the service of {@code previousEmploymentIds} is added:
 * the seniority date moves back by {@code recognisedDays}) or CUSTOM (a date set by HR with a reason). Consumers:
 * T&amp;A (seniority leave), Payroll (seniority allowances); severance service time stays Payroll's (BR-PPL-074).
 *
 * @param effectiveDate the hire date of the employment
 */
public record SeniorityRecognised(UUID tenantId, UUID legalEntityId, UUID personId, UUID employmentId,
        LocalDate effectiveDate, String mode, LocalDate seniorityDate, LocalDate originalHireDate, int recognisedDays,
        List<UUID> previousEmploymentIds) implements PeopleEvent {

    @Override
    public String eventType() {
        return "people.SeniorityRecognised";
    }
}
