package vn.yourhrm.payroll.api;

import java.time.LocalDate;
import java.util.UUID;

/**
 * {@code pay.CompensationCatalogueChanged} (IF-PAY-P-01/P-02, US-PAY-015/016): a pay component, a pay scale or one of
 * its steps, or a grade band changed. Consumers (People salary records, Recruitment offers) re-read the catalogue
 * through the read API; the event carries codes and dates only, never amounts (D7).
 *
 * @param kind          COMPONENT, PAY_SCALE, PAY_SCALE_STEP or GRADE_BAND
 * @param change        CREATED, CHANGED or DEACTIVATED
 * @param code          the component or pay scale code (null for a grade band)
 * @param stepCode      the step, for PAY_SCALE_STEP
 * @param gradeId       the Core grade of a step or band, when any
 * @param legalEntityId the legal entity the entry is limited to; null = tenant-wide
 * @param effectiveFrom first day the change applies to
 */
public record CompensationCatalogueChanged(UUID tenantId, String kind, String change, UUID entryId, String code,
        String stepCode, UUID gradeId, UUID legalEntityId, LocalDate effectiveFrom) implements PayrollEvent {

    public static final String TYPE = "pay.CompensationCatalogueChanged";

    @Override
    public String eventType() {
        return TYPE;
    }

    @Override
    public String aggregateType() {
        return "compensation_catalogue";
    }

    @Override
    public UUID aggregateId() {
        return entryId;
    }

    @Override
    public LocalDate effectiveDate() {
        return effectiveFrom;
    }
}
