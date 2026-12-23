package vn.yourhrm.people.api;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/**
 * {@code people.WorkSuspensionChanged} (BR-PPL-082, Dev3 ppl-p2): a suspension of work during a discipline
 * investigation (art. 128 [verify-legal]) started, was changed, ended or cancelled. Consumers: Payroll pays
 * {@code advancePct} percent of the salary as an advance for the days; when it ends with NOT_DISCIPLINED the employee
 * gets the full salary for the period ({@code fullPayBack}). T&A treats the days as an absence of the type the tenant
 * maps for suspension.
 *
 * @param status  ACTIVE | ENDED | CANCELLED
 * @param outcome NOT_DISCIPLINED | DISCIPLINED | DISMISSED, null while ACTIVE
 */
public record WorkSuspensionChanged(UUID tenantId, UUID legalEntityId, UUID personId, UUID employmentId,
        LocalDate effectiveDate, UUID suspensionId, LocalDate fromDate, LocalDate toDate, BigDecimal advancePct,
        String status, String outcome, boolean fullPayBack, UUID decisionId) implements PeopleEvent {

    @Override
    public String eventType() {
        return "people.WorkSuspensionChanged";
    }
}
