package vn.yourhrm.saas.api;

import java.time.LocalDate;
import java.util.UUID;

/**
 * The steps of assisted provisioning (BR-SAAS-003, US-SAAS-004) that create Core data, declared by SaaS and
 * implemented by Core (SaaS never imports Core). Every method is called inside the NEW tenant's {@code TenantContext}
 * (no user account), each in its own Core transaction. The {@code discard*} methods are the saga's compensations: they
 * undo what the matching step created, and are no-ops when it no longer exists.
 */
public interface TenantBootstrap {

    /** The first legal entity of the wizard (BR-SAAS-002: Core owns the legal-entity master). */
    record FirstLegalEntity(String code, String legalNameVi, String legalNameEn, String taxCode, String adminUnitCode,
            String addressLine, LocalDate validFrom) {
    }

    /** The Tenant Owner's user account, linked to the Keycloak identity invited by SaaS. */
    record OwnerAccount(UUID identityId, String login, String displayName, String email, String locale) {
    }

    /** Creates the first legal entity (ACTIVE) and returns its id; the plan's legal-entity limit applies. */
    UUID createFirstLegalEntity(FirstLegalEntity legalEntity);

    void discardFirstLegalEntity(UUID legalEntityId);

    /**
     * Seeds the tenant's reference data: company group profile, default org unit types, employee categories and the
     * system roles. Idempotent.
     */
    void seedReferenceData();

    /** Creates the owner's user account with the TENANT_OWNER role, tenant-wide; returns the user account id. */
    UUID createOwnerAccount(OwnerAccount owner);

    void discardOwnerAccount(UUID userAccountId);
}
