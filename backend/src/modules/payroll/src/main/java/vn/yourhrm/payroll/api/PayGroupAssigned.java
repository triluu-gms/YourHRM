package vn.yourhrm.payroll.api;

import java.time.LocalDate;
import java.util.UUID;

/**
 * {@code pay.PayGroupAssigned} (IF-PAY-P-19, BR-PAY-085, US-PAY-021): one row of the employment → pay group
 * assignment was created or changed. Consumers upsert by {@code assignmentId} and keep the highest
 * {@code sourceVersion}. Emitted for every row a change touches: the new row, a row whose dates were shortened or
 * split, and a row that was cancelled ({@code status} CANCELLED, P8-02). Carries no amounts.
 *
 * @param validTo exclusive; null = open
 * @param source  RULE, MANUAL or OPENING_LOAD
 * @param status  ACTIVE or CANCELLED
 */
public record PayGroupAssigned(UUID tenantId, UUID legalEntityId, UUID assignmentId, UUID employmentId,
        UUID payGroupId, String payGroupCode, LocalDate validFrom, LocalDate validTo, String source, String status,
        long sourceVersion) implements PayrollEvent {

    public static final String TYPE = "pay.PayGroupAssigned";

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
        return validFrom;
    }
}
