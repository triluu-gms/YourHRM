package vn.yourhrm.keycloak.sso;

import jakarta.ws.rs.core.Response;
import java.util.Map;
import org.jboss.logging.Logger;
import org.keycloak.authentication.AuthenticationFlowContext;
import org.keycloak.authentication.AuthenticationFlowError;
import org.keycloak.authentication.authenticators.broker.AbstractIdpAuthenticator;
import org.keycloak.authentication.authenticators.broker.util.SerializedBrokeredIdentityContext;
import org.keycloak.broker.provider.BrokeredIdentityContext;
import org.keycloak.events.Errors;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.representations.JsonWebToken;

/**
 * D-dev3-11 / D-dev3-15 (3): the only step of the first-broker-login flow "yhrm sso link existing". It never creates
 * a user: the backend ({@link LinkCallback}, rule {@code SsoJitLinkService.decide}) names the ONE active tenant user
 * the federated identity belongs to, and this step sets that Keycloak user, so Keycloak links the federated identity
 * to it. Anything else (no match, several, JIT off, the backend unreachable or slow, an unknown or disabled user, a user
 * already linked to another account of this IdP) is refused with the "contact your HR administrator" page.
 * <p>
 * The claim comes from the broker's yhrm mappers ({@code SsoConnection.mappers()}): {@code yhrm_employee_code} when
 * the connection matches by employee code, {@code yhrm_upn} by UPN, otherwise the e-mail. The e-mail counts as
 * verified when the IdP trusts e-mails or the IdP's ID token says {@code email_verified=true}.
 */
public class SsoJitLinkAuthenticator extends AbstractIdpAuthenticator {

    private static final Logger LOG = Logger.getLogger(SsoJitLinkAuthenticator.class);

    static final String ATTR_UPN = "yhrm_upn";
    static final String ATTR_EMPLOYEE_CODE = "yhrm_employee_code";
    static final String NOT_LINKED = "yhrmSsoNotLinked";
    static final String UNAVAILABLE = "yhrmSsoLinkUnavailable";

    private final LinkCallback callback;

    public SsoJitLinkAuthenticator(LinkCallback callback) {
        this.callback = callback;
    }

    /** The claim type and value the backend matches on. */
    record Claim(String type, String value) {
    }

    static Claim claim(String employeeCode, String upn, String email) {
        if (employeeCode != null && !employeeCode.isBlank()) {
            return new Claim("EMPLOYEE_CODE", employeeCode);
        }
        if (upn != null && !upn.isBlank()) {
            return new Claim("UPN", upn);
        }
        return new Claim("EMAIL", email);
    }

    static boolean emailVerified(boolean trustEmail, Object idToken) {
        if (trustEmail) {
            return true;
        }
        if (idToken instanceof JsonWebToken t) {
            Object v = t.getOtherClaims().get("email_verified");
            return Boolean.TRUE.equals(v) || "true".equals(v);
        }
        if (idToken instanceof Map<?, ?> m) {                    // deserialized from the authentication session
            Object v = m.get("email_verified");
            return Boolean.TRUE.equals(v) || "true".equals(v);
        }
        return false;
    }

    @Override
    protected void authenticateImpl(AuthenticationFlowContext context, SerializedBrokeredIdentityContext serialized,
            BrokeredIdentityContext broker) {
        String alias = broker.getIdpConfig().getAlias();
        Claim claim = claim(broker.getUserAttribute(ATTR_EMPLOYEE_CODE), broker.getUserAttribute(ATTR_UPN),
                broker.getEmail());
        boolean verified = emailVerified(broker.getIdpConfig().isTrustEmail(),
                broker.getContextData().get("VALIDATED_ID_TOKEN"));
        LinkCallback.Answer answer;
        try {
            answer = callback.decide(alias, claim.type(), claim.value(), verified);
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            LOG.warnf("SSO link decision for broker %s failed (refused): %s", alias, e.toString());
            sendFailureChallenge(context, Response.Status.SERVICE_UNAVAILABLE, Errors.FEDERATED_IDENTITY_EXISTS,
                    UNAVAILABLE, AuthenticationFlowError.INTERNAL_ERROR);
            return;
        }
        RealmModel realm = context.getRealm();
        KeycloakSession session = context.getSession();
        UserModel user = answer.linked() && answer.identityId() != null
                ? session.users().getUserById(realm, answer.identityId()) : null;
        if (user == null || !user.isEnabled() || session.users().getFederatedIdentity(realm, user, alias) != null) {
            LOG.infof("SSO first sign-in through broker %s refused: %s", alias,
                    answer.linked() ? "user unknown, disabled or already linked" : answer.reason());
            sendFailureChallenge(context, Response.Status.FORBIDDEN, Errors.USER_NOT_FOUND, NOT_LINKED,
                    AuthenticationFlowError.INVALID_USER);
            return;
        }
        context.setUser(user);
        context.success();
    }

    @Override
    protected void actionImpl(AuthenticationFlowContext context, SerializedBrokeredIdentityContext serialized,
            BrokeredIdentityContext broker) {
        authenticateImpl(context, serialized, broker);
    }

    @Override
    public boolean requiresUser() {
        return false;
    }

    @Override
    public boolean configuredFor(KeycloakSession session, RealmModel realm, UserModel user) {
        return true;
    }
}
