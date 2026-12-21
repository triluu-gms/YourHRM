package vn.yourhrm.saas.internal.application.cache;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * One cache eviction to apply on every instance (ADR-0010 §4 "Caffeine per pack version, invalidated on the
 * pack-published or override event via Valkey pub/sub"). Carries keys only, never values.
 *
 * @param kind     what changed
 * @param tenantId the tenant whose entries go; {@code null} for {@link Kind#LEGAL_PACKS}, {@link Kind#FLAGS} and {@link Kind#ALL}
 */
public record CacheInvalidation(Kind kind, UUID tenantId) {

    public enum Kind {
        /** A pack was published: the current-pack pointer and the key catalogue. */
        LEGAL_PACKS,
        /** A tenant's override set was activated: its ACTIVE-set pointer. */
        LEGAL_OVERRIDES,
        /** A tenant's subscription or entitlements changed: its resolved capabilities. */
        ENTITLEMENTS,
        /** A tenant's release ring or toggle opt-ins changed. */
        TOGGLES,
        /** An operator changed a tenant's quotas. */
        QUOTAS,
        /** An operator changed a feature flag or kill-switch (BR-SAAS-009): every tenant's flag state. */
        FLAGS,
        /** A tenant's API client was changed, rotated or revoked (BR-SAAS-056). */
        API_CLIENTS,
        /** Everything (after a pub/sub reconnect, when messages may have been missed). */
        ALL
    }

    public CacheInvalidation {
        Objects.requireNonNull(kind, "kind");
        if ((kind == Kind.LEGAL_PACKS || kind == Kind.FLAGS || kind == Kind.ALL) != (tenantId == null)) {
            throw new IllegalArgumentException(kind + (tenantId == null ? " needs a tenant" : " is not per tenant"));
        }
    }

    public static CacheInvalidation packs() {
        return new CacheInvalidation(Kind.LEGAL_PACKS, null);
    }

    public static CacheInvalidation all() {
        return new CacheInvalidation(Kind.ALL, null);
    }

    /** {@code KIND} or {@code KIND:tenant}. */
    public String encode() {
        return tenantId == null ? kind.name() : kind.name() + ":" + tenantId;
    }

    /** The message read back; empty for anything malformed (a foreign publisher on the channel is ignored). */
    public static Optional<CacheInvalidation> decode(String message) {
        if (message == null) {
            return Optional.empty();
        }
        try {
            int colon = message.indexOf(':');
            Kind kind = Kind.valueOf(colon < 0 ? message : message.substring(0, colon));
            UUID tenant = colon < 0 ? null : UUID.fromString(message.substring(colon + 1));
            return Optional.of(new CacheInvalidation(kind, tenant));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}
