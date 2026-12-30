package vn.yourhrm.people.api;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/**
 * {@code people.AppraisalFinalised} (OUT-27, BR-PPL-093; Payroll IF-PAY-C-39): the final, locked result of one
 * appraisal, for the performance bonus / KPI-linked pay formulas and the salary review. Published per appraisal when
 * its cycle is finalised (or a probation appraisal is finalised). {@code effectiveDate} is the period end. A
 * {@code MONTHLY_KPI} cycle carries the monthly KPI score of KPI-linked pay (open question Q4): {@code periodStart} is
 * the first day of the pay month.
 *
 * <p>Payload (D7): ids, codes, period and the score / rating (P2); no name, no comment, no P3 value.
 *
 * @param scoreMax the top of the form's score scale, so consumers can normalise {@code score}
 */
public record AppraisalFinalised(UUID tenantId, UUID legalEntityId, UUID personId, UUID employmentId,
        LocalDate effectiveDate, UUID appraisalId, UUID cycleId, String cycleCode, String appraisalType,
        LocalDate periodStart, LocalDate periodEnd, BigDecimal score, BigDecimal scoreMax, String ratingCode,
        String recommendation) implements PeopleEvent {

    @Override
    public String eventType() {
        return "people.AppraisalFinalised";
    }
}
