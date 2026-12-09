package vn.yourhrm.saas.api;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * A tenant's legal-parameter override set became ACTIVE after approval (US-SAAS-034, ADR-0010 §4): from now on
 * {@code LegalParameters} answers with {@code overrideVersion}. Consumers (Payroll, T&A) use it to drop cached
 * parameters and to decide whether already calculated periods from {@code effectiveDate} need a recalculation.
 *
 * @param changedKeys            keys whose override lines differ from the previous ACTIVE set (added, changed or
 *                               removed), sorted
 * @param effectiveDate          earliest {@code valid_from} among the changed lines, old and new
 * @param supersededOverrideSetId the previous ACTIVE set, null for the tenant's first one
 * @param tenantWide             a TENANT-level line changed: every legal entity of the tenant is affected
 * @param legalEntityIds         legal entities with a changed LEGAL_ENTITY or LOCATION line (sorted); with
 *                               {@code tenantWide} false these are the only ones affected
 */
public record LegalParameterOverridesActivated(UUID tenantId, UUID overrideSetId, int overrideVersion,
        UUID supersededOverrideSetId, List<String> changedKeys, LocalDate effectiveDate, boolean tenantWide,
        List<UUID> legalEntityIds) implements SaasEvent {

    public static final String TYPE = "saas.LegalParameterOverridesActivated";

    public LegalParameterOverridesActivated {
        changedKeys = List.copyOf(changedKeys);
        legalEntityIds = legalEntityIds == null ? List.of() : List.copyOf(legalEntityIds);
    }

    @Override
    public String eventType() {
        return TYPE;
    }

    @Override
    public UUID legalEntityId() {
        return null;
    }

    @Override
    public String aggregateType() {
        return "legal_param_override_set";
    }

    @Override
    public UUID aggregateId() {
        return overrideSetId;
    }
}
