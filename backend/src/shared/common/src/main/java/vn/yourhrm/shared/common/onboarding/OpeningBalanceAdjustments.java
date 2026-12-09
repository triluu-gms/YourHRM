package vn.yourhrm.shared.common.onboarding;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * SPI of the go-live onboarding (BR-SAAS-088, US-SAAS-068), implemented by SaaS: the lines of an APPROVED opening-balance
 * adjustment batch, read by the owner module that consumes {@code saas.OpeningBalanceAdjustmentApproved} (the event is
 * a pointer, D7: amounts never travel on the bus). Runs in the caller's {@code TenantContext}.
 */
public interface OpeningBalanceAdjustments {

    /**
     * One adjustment: {@code delta} is added to the ledger value of ({@code employeeNo}, {@code month},
     * {@code code}). Ledger {@code YTD}: {@code code} is a {@code pay.ytd_balance} balance code.
     */
    record Line(int lineNo, String ledger, String employeeNo, LocalDate month, String code, BigDecimal delta) {
    }

    /** @param status APPROVED or APPLIED */
    record Batch(UUID id, String batchNo, UUID legalEntityId, String reason, String status, List<Line> lines) {

        public Batch {
            lines = List.copyOf(lines);
        }
    }

    /** The batch when it is APPROVED or APPLIED; empty otherwise. */
    Optional<Batch> approved(UUID batchId);

    /** The owner module applied the batch's lines of {@code ledger}. */
    void markApplied(UUID batchId, String ledger);
}
