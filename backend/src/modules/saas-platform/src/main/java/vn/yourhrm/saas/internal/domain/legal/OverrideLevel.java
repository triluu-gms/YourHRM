package vn.yourhrm.saas.internal.domain.legal;

import java.util.UUID;

/**
 * Scope of a tenant override, from the least to the most specific; resolution is GLOBAL pack → TENANT →
 * LEGAL_ENTITY → LOCATION and the most specific matching override wins (ADR-0010, DESIGN §6, M3).
 */
public enum OverrideLevel {
    TENANT, LEGAL_ENTITY, LOCATION;

    /** The level of an override row: a location implies its legal entity (CHECK {@code legal_param_override_loc_ck}). */
    public static OverrideLevel of(UUID legalEntityId, UUID locationId) {
        return locationId != null ? LOCATION : legalEntityId != null ? LEGAL_ENTITY : TENANT;
    }

    /** True when a definition allowing overrides down to {@code this} accepts one at {@code level}. */
    public boolean allows(OverrideLevel level) {
        return level.ordinal() <= ordinal();
    }
}
