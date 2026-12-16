package vn.yourhrm.saas.internal.domain.identity;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Admin port to the identity provider (ADR-0005: Keycloak owns every credential, OTP, MFA enrolment and session; SaaS
 * only drives it). Adapters: {@code KeycloakIdentityProvider} (admin REST, realm {@code yourhrm}, one Keycloak
 * Organization per tenant) and {@code InMemoryIdentityProvider} (tests, {@code yhrm.saas.identity.provider=in-memory}).
 *
 * <p>Every call is idempotent, so a retried bus delivery or a repeated admin action is harmless. Identities are
 * Keycloak user ids ({@code core.user_account.identity_id}). Addresses handed in are passed through, never kept.
 */
public interface IdentityProvider {

    /** How the identity signs in. */
    enum LoginMode {
        /** Username + password (+ MFA when required). */
        PASSWORD,
        /** Former employee (OD-8, US-SAAS-027): one-time code to the personal e-mail, no password. */
        EMAIL_OTP
    }

    /** A new identity for a tenant user (ESS activation). {@code username} is unique realm-wide. */
    record NewIdentity(String username, String email, String displayName, String locale) {
    }

    /**
     * @param hasPassword    a password credential is set (the user finished activation)
     * @param mfaEnrolled    an OTP (TOTP) credential is set
     * @param mfaRequired    the conditional-MFA flag SaaS set on the identity
     * @param activeSessions open SSO sessions
     */
    record IdentityState(UUID identityId, boolean enabled, boolean emailVerified, boolean hasPassword,
            boolean mfaEnrolled, boolean mfaRequired, LoginMode loginMode, int activeSessions) {
    }

    /**
     * A security event of the identity provider (US-SAAS-029). {@code type} is normalised: LOGIN, LOGIN_ERROR,
     * LOCKOUT, LOGOUT, PASSWORD_CHANGED, MFA_ENROLLED, MFA_REMOVED, SESSION_REVOKED, OTHER. {@code ipAddress} is
     * pii:P2: shown in the report, never stored in {@code saas}.
     */
    record SecurityEvent(Instant at, String type, UUID identityId, String error, String ipAddress) {
    }

    /** Creates the identity in the tenant (Organization member) or returns the existing one with that username. */
    UUID ensureIdentity(UUID tenantId, NewIdentity identity);

    Optional<IdentityState> state(UUID identityId);

    /** Login on / off (Core user status, US-SAAS-026). Disabling also ends every session. */
    void setEnabled(UUID identityId, boolean enabled);

    /** Former employee: e-mail OTP to {@code personalEmail} only, password removed, sessions ended (US-SAAS-027). */
    void switchToEmailOtp(UUID identityId, String personalEmail);

    /** Rehire: back to password login with the work e-mail; the user sets a new password at next sign-in. */
    void restorePasswordLogin(UUID identityId, String workEmail);

    /**
     * Sends the ESS activation e-mail (US-SAAS-028): a one-time link valid for {@code lifespan}, first sign-in by the
     * e-mailed link, then the user sets their own password. No shared default password, no code to hand out.
     */
    void sendActivation(UUID identityId, Duration lifespan, String locale);

    /** Sets or clears the conditional-MFA flag; when set and no OTP is enrolled, enrolment is required at next login. */
    void setMfaRequired(UUID identityId, boolean required);

    /** Removes the identity's OTP credentials; enrolment is required again at next login if MFA is required. */
    void resetMfa(UUID identityId);

    /**
     * One signed-in session of an identity (US-SAAS-054 "my sessions"): the IdP session id, where it was opened from
     * and the clients (applications) it covers. Times in UTC.
     */
    record UserSession(String id, String ipAddress, Instant started, Instant lastAccess, List<String> clients) {
    }

    /** The identity's open sessions, newest first. */
    List<UserSession> sessions(UUID identityId);

    /** Ends one session of the identity; false when it is not (or no longer) one of that identity's sessions. */
    boolean endSession(UUID identityId, String sessionId);

    /** Ends every session of the identity. @return sessions ended */
    int logout(UUID identityId);

    /** Ends every session of every member of the tenant. @return members logged out */
    int logoutTenant(UUID tenantId);

    /** Pushes the tenant's password, lockout and session policy. */
    void applyPolicy(UUID tenantId, IdentityPolicy policy);

    /** Security events of the tenant's members between {@code from} and {@code to}, newest first, at most {@code max}. */
    List<SecurityEvent> securityEvents(UUID tenantId, Instant from, Instant to, int max);

    // ------------------------------------------------------------------ SSO brokering (BR-SAAS-040/041)

    /**
     * Creates or replaces the tenant's identity-provider broker (in its dedicated realm, or in the shared realm linked
     * to the tenant's Organization with its e-mail domains); {@code clientSecret} null keeps the stored one. The
     * secret is handed to Keycloak and never kept by SaaS (ADR-0005).
     */
    default void upsertBroker(UUID tenantId, SsoConnection.BrokerDefinition broker, String clientSecret) {
        throw new UnsupportedOperationException("SSO brokering is not supported by this identity provider");
    }

    /** Removes the broker (and its Organization link); absent = done. */
    default void removeBroker(UUID tenantId, String alias) {
        throw new UnsupportedOperationException("SSO brokering is not supported by this identity provider");
    }

    /** Marks the identity as SSO-only (attribute {@code yhrm_sso_only}); the Keycloak browser flow refuses a password. */
    default void setSsoOnly(UUID identityId, boolean ssoOnly) {
        throw new UnsupportedOperationException("SSO brokering is not supported by this identity provider");
    }

    // ------------------------------------------------------------------ multi-tenant accounts (BR-SAAS-044)

    /** Makes the identity a member of the tenant's Organization (shared realm); already a member = done. */
    default void addMember(UUID tenantId, UUID identityId) {
        throw new UnsupportedOperationException("Organization membership is not supported by this identity provider");
    }

    /** Removes the identity from the tenant's Organization; not a member = done. */
    default void removeMember(UUID tenantId, UUID identityId) {
        throw new UnsupportedOperationException("Organization membership is not supported by this identity provider");
    }

    // ------------------------------------------------------------------ SSO links (D-dev3-11)

    /** Removes the link of the identity to the tenant's broker {@code brokerAlias}; no link = done. */
    default void removeBrokerLink(UUID tenantId, UUID identityId, String brokerAlias) {
        throw new UnsupportedOperationException("SSO links are not supported by this identity provider");
    }
}
