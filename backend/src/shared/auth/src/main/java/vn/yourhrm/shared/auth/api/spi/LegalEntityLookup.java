package vn.yourhrm.shared.auth.api.spi;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * The legal entity a record belongs to, for the entitlement check of an endpoint addressed by that record's id
 * ({@code @Entitled(legalEntityOf = "pay.run")}, BR-SAAS-008). The owning module implements it for its records
 * (kinds {@code <module>.<record>}) so another module's endpoint can name them too (T&amp;A names {@code hr.employment}).
 * Called with the tenant context bound and outside any transaction: open a read-only one on the module's pool.
 */
public interface LegalEntityLookup {

    /** The record kinds answered, e.g. {@code pay.run}. */
    Set<String> kinds();

    /** The legal entity of record {@code id} of {@code kind}; empty when there is none visible to the tenant. */
    Optional<UUID> legalEntityOf(String kind, UUID id);
}
