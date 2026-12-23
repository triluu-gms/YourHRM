package vn.yourhrm.people.api;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/**
 * {@code people.MaterialLiabilityDecided} (BR-PPL-083, IF-PAY-C-18, Dev3 ppl-p2): a material liability (bồi thường
 * thiệt hại) was approved, or a decided one was cancelled ({@code status} CANCELLED). Payroll opens / closes a
 * DAMAGE_COMPENSATION deduction order of {@code monthlyAmount} per month from {@code firstPayMonth} up to
 * {@code compensationAmount}, capped by {@code DEDUCTION.DAMAGE_COMPENSATION.CAP_PCT} of the net (BR-PAY-092). Payroll's
 * deduction source code today is {@code people.DisciplinaryDecision} (PPL-INTEGRATE). No description (D7).
 *
 * @param status APPROVED | CANCELLED
 */
public record MaterialLiabilityDecided(UUID tenantId, UUID legalEntityId, UUID personId, UUID employmentId,
        LocalDate effectiveDate, UUID liabilityId, UUID decisionId, String decisionNo, BigDecimal compensationAmount,
        String currencyCode, BigDecimal monthlyAmount, LocalDate firstPayMonth, int instalmentCount,
        String status) implements PeopleEvent {

    @Override
    public String eventType() {
        return "people.MaterialLiabilityDecided";
    }
}
