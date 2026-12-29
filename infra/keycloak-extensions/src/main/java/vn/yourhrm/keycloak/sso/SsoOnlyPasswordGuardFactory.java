package vn.yourhrm.keycloak.sso;

import java.util.List;
import org.keycloak.Config;
import org.keycloak.authentication.Authenticator;
import org.keycloak.authentication.AuthenticatorFactory;
import org.keycloak.models.AuthenticationExecutionModel.Requirement;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.provider.ProviderConfigProperty;

/** Registers {@link SsoOnlyPasswordGuard} as {@code yhrm-sso-only-guard} (META-INF/services). */
public class SsoOnlyPasswordGuardFactory implements AuthenticatorFactory {

    public static final String ID = "yhrm-sso-only-guard";
    private static final SsoOnlyPasswordGuard INSTANCE = new SsoOnlyPasswordGuard();

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public String getDisplayType() {
        return "YourHRM SSO-only guard";
    }

    @Override
    public String getReferenceCategory() {
        return "password";
    }

    @Override
    public String getHelpText() {
        return "Refuses the password step of users with yhrm_sso_only=true and tells them to use the company SSO.";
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
        return INSTANCE;
    }

    @Override
    public void init(Config.Scope config) {
    }

    @Override
    public void postInit(KeycloakSessionFactory factory) {
    }

    @Override
    public void close() {
    }
}
