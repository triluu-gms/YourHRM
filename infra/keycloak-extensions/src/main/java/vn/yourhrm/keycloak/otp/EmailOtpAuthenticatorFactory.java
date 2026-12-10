package vn.yourhrm.keycloak.otp;

import java.util.List;
import org.keycloak.Config;
import org.keycloak.authentication.Authenticator;
import org.keycloak.authentication.AuthenticatorFactory;
import org.keycloak.models.AuthenticationExecutionModel.Requirement;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.provider.ProviderConfigProperty;
import org.keycloak.provider.ProviderConfigurationBuilder;

/** Registers {@link EmailOtpAuthenticator} as {@code yhrm-email-otp} (META-INF/services). */
public class EmailOtpAuthenticatorFactory implements AuthenticatorFactory {

    public static final String ID = "yhrm-email-otp";
    static final String LENGTH = "length";
    static final String TTL = "ttlSeconds";
    static final String ATTEMPTS = "maxAttempts";
    static final String RESEND = "resendSeconds";

    private static final EmailOtpAuthenticator INSTANCE = new EmailOtpAuthenticator();

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public String getDisplayType() {
        return "YourHRM e-mail one-time code";
    }

    @Override
    public String getReferenceCategory() {
        return "otp";
    }

    @Override
    public String getHelpText() {
        return "Sends a one-time code to the user's e-mail and checks it (second factor or former-employee sign-in).";
    }

    @Override
    public boolean isConfigurable() {
        return true;
    }

    @Override
    public Requirement[] getRequirementChoices() {
        return new Requirement[] {Requirement.REQUIRED, Requirement.ALTERNATIVE, Requirement.DISABLED};
    }

    @Override
    public boolean isUserSetupAllowed() {
        return false;
    }

    @Override
    public List<ProviderConfigProperty> getConfigProperties() {
        return ProviderConfigurationBuilder.create()
                .property().name(LENGTH).label("Code length").type(ProviderConfigProperty.STRING_TYPE)
                .defaultValue("6").helpText("Digits of the code").add()
                .property().name(TTL).label("Validity (seconds)").type(ProviderConfigProperty.STRING_TYPE)
                .defaultValue("300").helpText("How long a code is valid").add()
                .property().name(ATTEMPTS).label("Wrong codes allowed").type(ProviderConfigProperty.STRING_TYPE)
                .defaultValue("5").helpText("Wrong codes before the step fails and a new code is needed").add()
                .property().name(RESEND).label("Resend after (seconds)").type(ProviderConfigProperty.STRING_TYPE)
                .defaultValue("60").helpText("Minimum time between two codes").add()
                .build();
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
