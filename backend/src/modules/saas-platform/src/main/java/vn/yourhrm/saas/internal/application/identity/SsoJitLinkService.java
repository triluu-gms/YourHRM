package vn.yourhrm.saas.internal.application.identity;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.saas.internal.domain.identity.IdentityProvider;
import vn.yourhrm.saas.internal.domain.identity.SsoConnection.MatchClaim;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.saas.internal.infra.identity.IdentityStore;
import vn.yourhrm.saas.internal.infra.identity.SsoStore;
import vn.yourhrm.saas.internal.infra.identity.SsoStore.StoredConnection;
import vn.yourhrm.shared.auth.api.spi.TenantUserDirectory;
import vn.yourhrm.shared.auth.api.spi.TenantUserDirectory.DirectoryUser;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * JIT link of a first SSO sign-in (D-dev3-11, BR-SAAS-041 "link to an existing user"): never creates a user (that is
 * SCIM, BR-SAAS-042). The connection's claim (e-mail / UPN = login / employee code of the linked employment,
 * D-dev3-16) must match exactly ONE ACTIVE user
 * of the connection's own tenant that already has an identity; by e-mail only when the IdP verified it. Never another
 * tenant: the directory searched is the tenant's. Every decision is in {@code saas.identity_action}
 * ({@code SSO_LINKED} / {@code SSO_LINK_REJECTED}) with the claim TYPE and the reason, never the claim value. A link
 * is removed only by a Tenant Admin ({@link #removeLink}).
 */
@Service
public class SsoJitLinkService {

    /** The IdP's sign-in as Keycloak hands it over: the connection, the claim value, whether the e-mail is verified. */
    public record SignIn(String brokerAlias, String claimType, String claimValue, boolean emailVerified) {

        /** Without the claim type (it is then not checked against the connection). */
        public SignIn(String brokerAlias, String claimValue, boolean emailVerified) {
            this(brokerAlias, null, claimValue, emailVerified);
        }
    }

    /** Linked to {@code identityId} (the user's identity), or rejected with {@code reason}. */
    public record Decision(boolean linked, UUID userAccountId, UUID identityId, String reason) {

        static Decision rejected(String reason) {
            return new Decision(false, null, null, reason);
        }
    }

    private final SsoStore store;
    private final IdentityStore actions;
    private final TenantUserDirectory directory;
    private final IdentityProvider idp;
    private final StepUp stepUp;
    private final TransactionTemplate tx;

    SsoJitLinkService(SsoStore store, IdentityStore actions, TenantUserDirectory directory, IdentityProvider idp,
            StepUp stepUp, @Qualifier(SaasDb.TX) PlatformTransactionManager tm) {
        this.store = store;
        this.actions = actions;
        this.directory = directory;
        this.idp = idp;
        this.stepUp = stepUp;
        this.tx = new TransactionTemplate(tm);
    }

    /** Decides the link of a first SSO sign-in to the bound tenant's users and records the decision. */
    public Decision decide(SignIn in) {
        UUID tenant = TenantContext.current().tenantId();
        StoredConnection c = tx.execute(s -> store.list(tenant)).stream()
                .filter(x -> x.brokerAlias().equals(in.brokerAlias())).findFirst().orElse(null);
        Decision d = c == null ? Decision.rejected("UNKNOWN_CONNECTION") : decide(c, in, directory.withIdentity(tenant));
        String claimType = c == null ? "-" : c.connection().matchClaim().name();
        String alias = c == null ? "-" : c.connection().alias();
        tx.executeWithoutResult(s -> actions.action(tenant, d.linked() ? "SSO_LINKED" : "SSO_LINK_REJECTED",
                d.userAccountId(), null, "DONE", d.linked() ? Map.of("alias", alias, "claimType", claimType)
                        : Map.of("alias", alias, "claimType", claimType, "reason", d.reason())));
        return d;
    }

    static Decision decide(StoredConnection c, SignIn in, List<DirectoryUser> users) {
        if (!c.connection().enabled()) {
            return Decision.rejected("CONNECTION_DISABLED");
        }
        if (!c.connection().jitLink()) {
            return Decision.rejected("JIT_LINK_OFF");
        }
        String value = in.claimValue() == null ? "" : in.claimValue().strip().toLowerCase(Locale.ROOT);
        if (value.isEmpty()) {
            return Decision.rejected("CLAIM_MISSING");
        }
        MatchClaim claim = c.connection().matchClaim();
        if (in.claimType() != null && !in.claimType().equals(claim.name())) {
            // Keycloak sent another claim than the connection matches on (its mapper did not fill the attribute)
            return Decision.rejected("CLAIM_MISSING");
        }
        if (claim == MatchClaim.EMAIL && !in.emailVerified()) {
            return Decision.rejected("EMAIL_NOT_VERIFIED");
        }
        if (claim == MatchClaim.EMPLOYEE_CODE && users.stream().allMatch(u -> u.employeeCode() == null)) {
            // D-dev3-16: until Core provides the employee code, refused rather than guessed from the login
            return Decision.rejected("EMPLOYEE_CODE_NOT_SUPPORTED");
        }
        List<DirectoryUser> matches = users.stream()
                .filter(u -> "ACTIVE".equals(u.status()) && u.identityId() != null)
                .filter(u -> value.equals(lower(key(claim, u))))
                .toList();
        if (matches.isEmpty()) {
            return Decision.rejected("NO_MATCH");
        }
        if (matches.size() > 1) {
            return Decision.rejected("AMBIGUOUS");
        }
        DirectoryUser u = matches.getFirst();
        return new Decision(true, u.userAccountId(), u.identityId(), null);
    }

    /** A Tenant Admin removes a user's SSO link to the connection (step-up); the user signs in again to re-link. */
    public void removeLink(UUID connectionId, UUID userAccountId) {
        stepUp.require();
        TenantContext ctx = TenantContext.current();
        UUID tenant = ctx.tenantId();
        StoredConnection c = tx.execute(s -> store.find(tenant, connectionId, false))
                .orElseThrow(() -> ApiException.notFound("SSO connection", connectionId));
        DirectoryUser u = directory.find(tenant, userAccountId).filter(x -> x.identityId() != null)
                .orElseThrow(() -> ApiException.notFound("user", userAccountId));
        idp.removeBrokerLink(tenant, u.identityId(), c.brokerAlias());
        tx.executeWithoutResult(s -> actions.action(tenant, "SSO_LINK_REMOVED", userAccountId, ctx.userAccountId(),
                "DONE", Map.of("alias", c.connection().alias())));
    }

    /** The user's value for the claim; by employee code only an account linked to an employment has one. */
    private static String key(MatchClaim claim, DirectoryUser u) {
        return switch (claim) {
            case EMAIL -> u.email();
            case UPN -> u.login();
            case EMPLOYEE_CODE -> u.employmentId() == null ? null : u.employeeCode();
        };
    }

    private static String lower(String s) {
        return s == null ? null : s.strip().toLowerCase(Locale.ROOT);
    }
}
