package vn.yourhrm.payroll.api;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * {@code pay.SiContributionPosted} (IF-PAY-P-08, US-PAY-064): the contribution month of an employment was written to
 * Payroll's SI history (a run was approved, an opening balance loaded or an adjustment made). Statuses per type, no
 * amounts (D7): consumers read the history through {@link SiContributionHistory}.
 *
 * @param source    RUN, OPENING or ADJUSTMENT
 * @param statuses  {@code TYPE:STATUS} per insurance type, e.g. {@code SI:CONTRIBUTE}
 */
public record SiContributionPosted(UUID tenantId, UUID legalEntityId, UUID personId, UUID employmentId,
        LocalDate contributionMonth, String source, List<String> statuses, UUID runId) implements PayrollEvent {

    public static final String TYPE = "pay.SiContributionPosted";

    public SiContributionPosted {
        statuses = statuses == null ? List.of() : List.copyOf(statuses);
    }

    @Override
    public String eventType() {
        return TYPE;
    }

    @Override
    public String aggregateType() {
        return "employment";
    }

    @Override
    public UUID aggregateId() {
        return employmentId;
    }

    @Override
    public LocalDate effectiveDate() {
        return contributionMonth;
    }
}
