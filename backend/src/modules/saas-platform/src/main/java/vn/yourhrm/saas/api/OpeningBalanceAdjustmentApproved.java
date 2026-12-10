package vn.yourhrm.saas.api;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * An opening-balance adjustment batch of a locked legal entity was approved (BR-SAAS-088, US-SAAS-068). A pointer only
 * (D7): the owner module of each ledger reads the lines through
 * {@code shared.common.onboarding.OpeningBalanceAdjustments}, applies them as its own adjustment input and marks the
 * ledger applied. Ledgers: {@code YTD} (Payroll, {@code pay.ytd_balance} source ADJUSTMENT).
 */
public record OpeningBalanceAdjustmentApproved(UUID tenantId, UUID legalEntityId, UUID batchId, String batchNo,
        List<String> ledgers, LocalDate effectiveDate) implements SaasEvent {

    public static final String TYPE = "saas.OpeningBalanceAdjustmentApproved";

    public OpeningBalanceAdjustmentApproved {
        ledgers = List.copyOf(ledgers);
    }

    @Override
    public String eventType() {
        return TYPE;
    }

    @Override
    public String aggregateType() {
        return "golive_adjustment_batch";
    }

    @Override
    public UUID aggregateId() {
        return batchId;
    }
}
