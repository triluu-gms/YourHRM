package vn.yourhrm.saas.internal.infra.identity;

import java.util.regex.Pattern;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/**
 * Where the Keycloak admin REST API is and which credential manages which realm (ADR-0005, SP-8 decision c):
 * <ul>
 *   <li>the shared realm ({@code yhrm.saas.identity.keycloak.realm}, default {@code yourhrm}): every SHARED tenant,
 *       one Organization each, managed by the shared realm's service account;</li>
 *   <li>the realm of a DEDICATED tenant ({@code yhrm-t-<slug>}, {@code saas.tenant.identity_realm}), created from
 *       the shared realm as template and managed by the {@code master} realm's realm-administration client
 *       ({@code yhrm.saas.identity.keycloak.realm-admin.*}). Without that client no dedicated realm can be made.</li>
 * </ul>
 */
final class KeycloakAdmin {

    /** Name prefix of a dedicated tenant's realm; the DB CHECK {@code tenant_identity_realm_ck} enforces it too. */
    static final String DEDICATED_PREFIX = "yhrm-t-";
    private static final Pattern DEDICATED = Pattern.compile("^yhrm-t-[a-z0-9-]{1,50}$");

    private final String baseUrl;
    private final String sharedRealm;
    private final KeycloakAdminToken shared;
    private final KeycloakAdminToken realmAdmin;

    KeycloakAdmin(RestClient http, JsonMapper json, String baseUrl, String sharedRealm, String sharedAdminRealm,
            String clientId, String clientSecret, String realmAdminRealm, String realmAdminClientId,
            String realmAdminSecret) {
        this.baseUrl = baseUrl.replaceAll("/+$", "");
        this.sharedRealm = sharedRealm;
        this.shared = new KeycloakAdminToken(http, json, this.baseUrl, sharedAdminRealm, clientId, clientSecret);
        this.realmAdmin = new KeycloakAdminToken(http, json, this.baseUrl, realmAdminRealm, realmAdminClientId,
                realmAdminSecret);
    }

    /** The realm of a DEDICATED tenant with slug {@code slug}. */
    static String dedicatedRealmName(String slug) {
        String name = DEDICATED_PREFIX + slug;
        if (!DEDICATED.matcher(name).matches()) {
            throw new IllegalArgumentException("Not a valid dedicated realm name: " + name);
        }
        return name;
    }

    static boolean isDedicated(String realm) {
        return realm != null && DEDICATED.matcher(realm).matches();
    }

    String baseUrl() {
        return baseUrl;
    }

    String sharedRealm() {
        return sharedRealm;
    }

    /** {@code realm}, or the shared realm when null. */
    String realm(String realm) {
        return realm == null ? sharedRealm : realm;
    }

    boolean canManageDedicatedRealms() {
        return realmAdmin.configured();
    }

    /** Bearer token that may administer {@code realm} (null = shared realm). */
    String token(String realm) {
        return realm(realm).equals(sharedRealm) ? shared.get() : realmAdminToken();
    }

    /** Token of the realm-administration client: creates, deletes and administers the dedicated realms. */
    String realmAdminToken() {
        if (!realmAdmin.configured()) {
            throw new IllegalStateException("A dedicated tenant realm needs the realm-administration client"
                    + " (yhrm.saas.identity.keycloak.realm-admin.client-id), which is not configured");
        }
        return realmAdmin.get();
    }

    /**
     * Forgets the realm-administration token, so the next call gets one with the roles of a realm created since
     * (Keycloak evaluates admin rights from the token's roles).
     */
    void refreshRealmAdminToken() {
        realmAdmin.invalidate();
    }

    /** Admin REST URL of {@code path} in {@code realm} (null = shared realm). */
    String url(String realm, String path) {
        return baseUrl + "/admin/realms/" + realm(realm) + path;
    }
}
