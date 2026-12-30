package vn.yourhrm.people.api;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/**
 * {@code people.RewardApproved} (BR-PPL-085, BRD OUT-25, Dev3 ppl-p2): a reward was approved through the Core workflow.
 * When {@code payable} (CASH with an amount) Payroll adds {@code amount} as a variable input of component
 * {@code componentCode} in the pay period of {@code targetPayMonth}, taxed when {@code taxable} (the PIT exemption of
 * some State rewards is Payroll's rule). Non-cash rewards are published for the record (payable = false).
 *
 * @param rewardType CASH | CERTIFICATE | TITLE | IN_KIND
 */
public record RewardApproved(UUID tenantId, UUID legalEntityId, UUID personId, UUID employmentId,
        LocalDate effectiveDate, UUID rewardId, UUID decisionId, String decisionNo, String rewardType,
        String rewardLevel, BigDecimal amount, String currencyCode, boolean taxable, LocalDate targetPayMonth,
        String componentCode, boolean payable) implements PeopleEvent {

    @Override
    public String eventType() {
        return "people.RewardApproved";
    }
}
