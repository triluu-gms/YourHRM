package vn.yourhrm.saas.internal.application.identity;

/**
 * Keeps the own identity realm of every DEDICATED tenant ({@code yhrm-t-<slug>}, SP-8 decision c) in step with the
 * shared realm it was copied from: login flows, required actions, user profile, themes, locales, ACR map, SMTP,
 * events, OTP settings and the login client. Never touches what belongs to the tenant: its password, lockout and
 * session policy, its {@code tenant_id} claim, users, keys and Organization.
 *
 * <p>The shared realm's configuration is summarised by a fingerprint; each dedicated realm records the fingerprint it
 * was last brought to, so only realms that differ are synced. Adapters: {@code KeycloakRealmTemplateSync} (admin
 * REST) and {@code InMemoryRealmTemplateSync} (tests).
 */
public interface RealmTemplateSync {

    /** A dedicated realm as the identity provider has it: missing, or with the fingerprint applied (null = never). */
    record RealmState(boolean exists, String appliedFingerprint) {
    }

    /** The fingerprint of the shared realm's configuration now. */
    String templateFingerprint();

    RealmState state(String realm);

    /**
     * Brings {@code realm} to the shared realm's configuration and records the fingerprint applied (returned). The
     * login flows are rebuilt beside the bound ones and switched over in one realm update, so the realm never runs
     * without its flow.
     */
    String apply(String realm);
}
