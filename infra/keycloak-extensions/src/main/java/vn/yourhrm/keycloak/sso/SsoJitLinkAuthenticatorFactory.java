package vn.yourhrm.keycloak.sso;

import java.time.Duration;
import java.util.List;
import org.jboss.logging.Logger;
import org.keycloak.Config;
import org.keycloak.authentication.Authenticator;
import org.keycloak.authentication.AuthenticatorFactory;
import org.keycloak.models.AuthenticationExecutionModel.Requirement;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.provider.ProviderConfigProperty;

/**
 * Registers {@link SsoJitLinkAuthenticator} as {@code yhrm-sso-jit-link}. The callback is configured on the server,
 * not in the realm (so a realm export, and the dedicated realms copied from it, carry no secret): SPI options
 * {@code spi-authenticator-yhrm-sso-jit-link-<name>} or the environment variables
 * <pre>
 *   YHRM_KC_CALLBACK_URL         backend endpoint, e.g. http://backend:8080/internal/keycloak/sso-link
 *   YHRM_KC_CALLBACK_TOKEN_URL   token endpoint of the realm that holds client yhrm-keycloak-callback
 *   YHRM_KC_CALLBACK_CLIENT_ID   default yhrm-keycloak-callback
 *   YHRM_KC_CALLBACK_SECRET      its secret (DevOps: from the secret store)
 *   YHRM_KC_CALLBACK_TIMEOUT_MS  default 3000
 * </pre>
 * Unconfigured = every first SSO sign-in is refused (fail-closed).
 */
public class SsoJitLinkAuthenticatorFactory implements AuthenticatorFactory {

    public static final String ID = "yhrm-sso-jit-link";
    private static final Logger LOG = Logger.getLogger(SsoJitLinkAuthenticatorFactory.class);

    private volatile SsoJitLinkAuthenticator instance;

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public String getDisplayType() {
        return "YourHRM SSO link to an existing user";
    }

    @Override
    public String getReferenceCategory() {
        return "idp-link";
    }

    @Override
    public String getHelpText() {
        return "First broker login: asks YourHRM which existing active user the federated identity belongs to; "
                + "never creates a user; refuses when YourHRM does not answer.";
    }

    @Override
    public boolean isConfigurable() {
        return false;
    }

    @Override
    public Requirement[] getRequirementChoices() {
        return new Requirement[] {Requirement.REQUIRED, Requirement.DISABLED};
    }

    @Override
    public boolean isUserSetupAllowed() {
        return false;
    }

    @Override
    public List<ProviderConfigProperty> getConfigProperties() {
        return List.of();
    }

    @Override
    public Authenticator create(KeycloakSession session) {
        return instance;
    }

    @Override
    public void init(Config.Scope config) {
        long timeout = parse(get(config, "timeout-ms", "YHRM_KC_CALLBACK_TIMEOUT_MS", "3000"), 3000);
        LinkCallback.Settings s = new LinkCallback.Settings(get(config, "url", "YHRM_KC_CALLBACK_URL", null),
                get(config, "token-url", "YHRM_KC_CALLBACK_TOKEN_URL", null),
                get(config, "client-id", "YHRM_KC_CALLBACK_CLIENT_ID", "yhrm-keycloak-callback"),
                get(config, "secret", "YHRM_KC_CALLBACK_SECRET", null), Duration.ofMillis(timeout));
        if (!s.configured()) {
            LOG.warn("yhrm-sso-jit-link: callback not configured (YHRM_KC_CALLBACK_*); first SSO sign-ins are refused");
        }
        instance = new SsoJitLinkAuthenticator(new LinkCallback(s));
    }

    private static String get(Config.Scope config, String key, String env, String fallback) {
        String v = config == null ? null : config.get(key);
        if (v == null || v.isBlank()) {
            v = System.getenv(env);
        }
        return v == null || v.isBlank() ? fallback : v.strip();
    }

    private static long parse(String s, long fallback) {
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    @Override
    public void postInit(KeycloakSessionFactory factory) {
    }

    @Override
    public void close() {
    }
}
