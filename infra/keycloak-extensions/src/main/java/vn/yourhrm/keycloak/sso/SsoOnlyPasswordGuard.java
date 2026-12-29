package vn.yourhrm.keycloak.sso;

import jakarta.ws.rs.core.Response;
import org.keycloak.authentication.AuthenticationFlowContext;
import org.keycloak.authentication.AuthenticationFlowError;
import org.keycloak.authentication.Authenticator;
import org.keycloak.events.Errors;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;

/**
 * BR-SAAS-041 / D-dev3-09, D-dev3-15 (1): refuses the password step for a user the SaaS marked SSO-only (user attribute
 * {@code yhrm_sso_only=true}, set by {@code SsoService} per role). Placed in the "yhrm browser" flow after the
 * username form and before the password form; it reads the user attribute only (no call out). The error page tells
 * the person to go back and use the company's SSO button ({@code yhrmSsoOnly} in the yourhrm theme). Every other user
 * passes.
 */
public class SsoOnlyPasswordGuard implements Authenticator {

    static final String ATTR_SSO_ONLY = "yhrm_sso_only";
    static final String MESSAGE = "yhrmSsoOnly";

    @Override
    public void authenticate(AuthenticationFlowContext context) {
        UserModel user = context.getUser();
        if (!ssoOnly(user)) {
            context.success();
            return;
        }
        context.getEvent().user(user).error(Errors.INVALID_USER_CREDENTIALS);
        Response page = context.form().setError(MESSAGE).createErrorPage(Response.Status.FORBIDDEN);
        context.failureChallenge(AuthenticationFlowError.INVALID_USER, page);
    }

    static boolean ssoOnly(UserModel user) {
        return user != null && "true".equalsIgnoreCase(user.getFirstAttribute(ATTR_SSO_ONLY));
    }

    @Override
    public void action(AuthenticationFlowContext context) {
        authenticate(context);
    }

    @Override
    public boolean requiresUser() {
        return false;
    }

    @Override
    public boolean configuredFor(KeycloakSession session, RealmModel realm, UserModel user) {
        return true;
    }

    @Override
    public void setRequiredActions(KeycloakSession session, RealmModel realm, UserModel user) {
    }

    @Override
    public void close() {
    }
}
