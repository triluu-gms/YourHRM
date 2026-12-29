package vn.yourhrm.people.api;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * {@code people.ExpenseReimbursementApproved} (OUT-28, BR-PPL-112; Payroll IF-PAY-C-17 / BR-PAY-094): an expense claim
 * was finally approved and part of it is reimbursed through payroll. Carries only the lines whose expense type routes
 * to payroll, net of the cash advance they settle, summed per pay component and PIT flag. Lines routed to the finance
 * export never appear here. {@code effectiveDate} is the approval date; Payroll picks the pay period (next open run).
 *
 * <p>Payload (D7): ids, the claim number and amounts (P2); no description, no invoice data.
 */
public record ExpenseReimbursementApproved(UUID tenantId, UUID legalEntityId, UUID personId, UUID employmentId,
        LocalDate effectiveDate, UUID claimId, String claimNo, UUID costCentreId, String currencyCode,
        BigDecimal totalAmount, List<Item> items) implements PeopleEvent {

    /** One pay component of the reimbursement; {@code taxable} is the PIT flag of the expense type. */
    public record Item(String payComponentCode, boolean taxable, BigDecimal amount) {
    }

    public ExpenseReimbursementApproved {
        items = items == null ? List.of() : List.copyOf(items);
    }

    @Override
    public String eventType() {
        return "people.ExpenseReimbursementApproved";
    }
}
