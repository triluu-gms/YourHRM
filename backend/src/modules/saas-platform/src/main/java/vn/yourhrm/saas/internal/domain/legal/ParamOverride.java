package vn.yourhrm.saas.internal.domain.legal;

import java.time.LocalDate;
import java.util.UUID;

/**
 * A tenant override of one key ({@code saas.legal_param_override}) inside an override set.
 *
 * @param value   decoded like {@link DatedValue#value()}
 * @param validTo exclusive; {@code null} = open-ended
 */
public record ParamOverride(UUID id, UUID overrideSetId, String key, UUID legalEntityId, UUID locationId,
        LocalDate validFrom, LocalDate validTo, Object value, String justification, UUID evidenceDocId) {

    public OverrideLevel level() {
        return OverrideLevel.of(legalEntityId, locationId);
    }

    public boolean covers(LocalDate date) {
        return !date.isBefore(validFrom) && (validTo == null || date.isBefore(validTo));
    }

    /**
     * True when this override applies to a lookup for legal entity {@code le} and location {@code loc}: a
     * tenant-wide override always does, an LE override for that LE, a location override for that location only.
     */
    public boolean appliesTo(UUID le, UUID loc) {
        return switch (level()) {
            case TENANT -> true;
            case LEGAL_ENTITY -> legalEntityId.equals(le);
            case LOCATION -> locationId.equals(loc);
        };
    }
}
