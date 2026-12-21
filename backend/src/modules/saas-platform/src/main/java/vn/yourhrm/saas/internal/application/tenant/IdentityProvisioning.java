package vn.yourhrm.saas.internal.application.tenant;

import java.net.URI;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

/**
 * The identity provider side of provisioning (ADR-0005: Keycloak owns credentials, MFA and sessions; one Keycloak
 * Organization per tenant). Real adapter: {@code KeycloakIdentityProvisioning} (admin REST API, enabled by
 * {@code yhrm.saas.identity.keycloak.base-url}); otherwise {@code InMemoryIdentityProvisioning} (dev, tests).
 *
 * <p>Every operation names its realm: {@code null} is the shared realm (SHARED tenants); a DEDICATED tenant has its
 * own realm ({@link #createRealm}, SP-8 decision c), whose name is kept in {@code saas.tenant.identity_realm}.
 */
public interface IdentityProvisioning {

    /** The name of the dedicated realm of the tenant with slug {@code slug} ({@code yhrm-t-<slug>}). */
    String dedicatedRealmName(String slug);

    /**
     * Creates the DEDICATED tenant's own realm from the shared realm as template (login flows, theme, clients, user
     * profile, events, ACR map) with the token claim {@code tenant_id} fixed to {@code tenantId}. The tenant's
     * password, lockout and session policy then apply realm-wide, enforced by Keycloak. Fails when the realm exists.
     */
    void createRealm(UUID tenantId, String realm, String displayName);

    /** Deletes a realm made by {@link #createRealm} (compensation, purge). Missing = done. */
    void deleteRealm(String realm);

    /**
     * Whether a realm made by {@link #createRealm} accepts sign-ins; empty when the realm does not exist.
     */
    Optional<Boolean> realmEnabled(String realm);

    /**
     * Opens or closes a realm made by {@link #createRealm} for sign-in (P8: closed while the tenant is TERMINATING or
     * TERMINATED). Closing first ends every session of the realm, so no refresh token outlives it. Returns false when
     * the realm does not exist (nothing to do).
     */
    boolean setRealmEnabled(String realm, boolean enabled);

    /** Creates the tenant's Organization in {@code realm}; returns its id. */
    String createOrganization(String realm, UUID tenantId, String slug, String name);

    void deleteOrganization(String realm, String organizationId);

    /** What {@link #purgeOrganization} removed: the Organization and its members' accounts. */
    record OrganizationPurge(String organizationId, int usersDeleted, int usersKept) {
    }

    /**
     * Purge of a SHARED tenant (P8): deletes the tenant's Organization in {@code realm} (found by its attribute
     * {@code yhrm_tenant_id}) and the account of every member that belongs to no other Organization (with its
     * credentials and sessions); a member of another Organization only loses this membership ({@code usersKept}).
     * Empty when the tenant has no Organization (any more). Re-runnable after a partial failure.
     */
    Optional<OrganizationPurge> purgeOrganization(String realm, UUID tenantId);

    /** What {@link #setOrganizationSignIn} changed: accounts closed / opened, and members left open. */
    record OrganizationAccess(String organizationId, int changed, int skipped) {
    }

    /**
     * Closes or opens sign-in for a SHARED tenant (P8: closed while TERMINATING), which cannot close the shared realm.
     * Closing disables every member's account that belongs to no other Organization ({@code skipped}: those still
     * sign in to another tenant), marks it as closed by this tenant and ends its sessions; an account already disabled
     * for another reason (a leaver) is left as it is. Opening enables only the accounts this tenant closed. Re-runnable
     * after a partial failure. Empty when the tenant has no Organization.
     */
    Optional<OrganizationAccess> setOrganizationSignIn(String realm, UUID tenantId, boolean open);

    /**
     * Creates (or reuses, by e-mail) the owner's user, makes it a member of the Organization and requires a password
     * and an MFA factor before the first access (required actions UPDATE_PASSWORD, CONFIGURE_TOTP). No e-mail yet.
     */
    UUID inviteOwner(String realm, String organizationId, String email, String fullName, String locale);

    /**
     * Makes an EXISTING identity a member of the Organization as well (D-dev2-19: the owner of a source tenant joins
     * its sandbox with the same account; BR-SAAS-044: one identity, several tenants). Already a member = done; the
     * identity keeps its other memberships, credentials and MFA.
     */
    void addOrganizationMember(String realm, String organizationId, UUID identityId);

    /** Removes a user created by {@link #inviteOwner} (compensation). */
    void removeUser(String realm, UUID identityId);

    /**
     * Sends the owner the single-use activation link (US-SAAS-005): set the password and enrol MFA, valid for
     * {@code lifespan}; afterwards the browser returns to {@code redirectUri}.
     */
    void sendActivation(String realm, UUID identityId, Duration lifespan, URI redirectUri);

    /** True when the user has set a password and enrolled MFA (no required action left). */
    boolean setupComplete(String realm, UUID identityId);
}
