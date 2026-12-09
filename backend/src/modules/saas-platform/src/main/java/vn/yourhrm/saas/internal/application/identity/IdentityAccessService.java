package vn.yourhrm.saas.internal.application.identity;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.saas.internal.domain.identity.IdentityPolicy;
import vn.yourhrm.saas.internal.domain.identity.IdentityProvider;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.saas.internal.infra.identity.IdentityStore;
import vn.yourhrm.saas.internal.infra.identity.IdentityStore.StoredPolicy;
import vn.yourhrm.shared.auth.api.spi.TenantUserDirectory;
import vn.yourhrm.shared.auth.api.spi.TenantUserDirectory.DirectoryUser;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Tenant identity administration (EP-SAAS-04): the password / lockout / MFA / session policy (US-SAAS-022, 024, 025),
 * pushed to Keycloak after it is stored; forced logout of a user or the whole tenant and the user's own "log out
 * everywhere" (US-SAAS-025); MFA reset by an admin with step-up (US-SAAS-023). Keycloak is called outside the SaaS
 * transaction that stores the change, so an unreachable Keycloak never loses the policy: it stays {@code FAILED}
 * (retry with {@link #push}). Every Keycloak action is logged in {@code saas.identity_action} (row-audited).
 */
@Service
public class IdentityAccessService {

    private static final Logger log = LoggerFactory.getLogger(IdentityAccessService.class);

    /** The policy as the admin sees it; {@code defaults} = the tenant never saved one. */
    public record PolicyView(IdentityPolicy policy, int version, boolean defaults, String syncStatus,
            Instant syncedAt, String syncError, Set<String> privilegedRoles) {
    }

    public record LogoutResult(UUID userAccountId, int sessionsEnded) {
    }

    public record TenantLogoutResult(int usersLoggedOut) {
    }

    private final IdentityStore store;
    private final IdentityProvider idp;
    private final TenantUserDirectory directory;
    private final IdentitySyncService sync;
    private final StepUp stepUp;
    private final TransactionTemplate tx;

    IdentityAccessService(IdentityStore store, IdentityProvider idp, TenantUserDirectory directory,
            IdentitySyncService sync, StepUp stepUp, @Qualifier(SaasDb.TX) PlatformTransactionManager tm) {
        this.store = store;
        this.idp = idp;
        this.directory = directory;
        this.sync = sync;
        this.stepUp = stepUp;
        this.tx = new TransactionTemplate(tm);
    }

    // ------------------------------------------------------------------ policy

    public PolicyView policy() {
        UUID tenant = tenant();
        Set<String> privileged = directory.mfaRequiredRoleCodes(tenant);
        return tx.execute(s -> store.policy(tenant)
                .map(p -> view(p, privileged))
                .orElseGet(() -> new PolicyView(IdentityPolicy.defaults(), 0, true, "PENDING", null, null, privileged)));
    }

    /**
     * Validates and stores the policy ({@code expectedVersion} = the version read; 0 for the first save), pushes it to
     * Keycloak and, when the MFA rules changed, re-applies MFA-by-role to every user.
     */
    public PolicyView update(IdentityPolicy policy, int expectedVersion) {
        Map<String, String> violations = policy.violations();
        if (!violations.isEmpty()) {
            throw ApiException.unprocessable("invalid-identity-policy", "The identity policy is not valid: "
                    + violations, Map.of("violations", violations));
        }
        UUID tenant = tenant();
        UUID actor = TenantContext.current().userAccountId();
        IdentityPolicy before = tx.execute(s -> {
            StoredPolicy current = store.policy(tenant).orElse(null);
            int version = current == null ? 0 : current.version();
            if (version != expectedVersion) {
                throw ApiException.conflict("stale-version", "The identity policy was changed (version " + version
                        + "); reload and retry");
            }
            store.savePolicy(tenant, policy, actor);
            return current == null ? IdentityPolicy.defaults() : current.policy();
        });
        push(tenant, policy, actor);
        if (before.mfaEssRequired() != policy.mfaEssRequired()
                || !before.mfaExtraRoleCodes().equals(policy.mfaExtraRoleCodes())) {
            try {
                sync.enforceAll(actor);
            } catch (RuntimeException e) {
                log.warn("MFA enforcement after a policy change of tenant {} failed: {}", tenant, e.getMessage());
            }
        }
        return policy();
    }

    /** Pushes the stored policy again (after a failed push). */
    public PolicyView push() {
        UUID tenant = tenant();
        IdentityPolicy policy = tx.execute(s -> store.policy(tenant).map(StoredPolicy::policy)
                .orElseThrow(() -> ApiException.notFound("Identity policy", tenant)));
        push(tenant, policy, TenantContext.current().userAccountId());
        return policy();
    }

    private void push(UUID tenant, IdentityPolicy policy, UUID actor) {
        String error = null;
        try {
            idp.applyPolicy(tenant, policy);
        } catch (RuntimeException e) {
            error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            log.warn("Identity policy push for tenant {} failed: {}", tenant, error);
        }
        String failure = error;
        tx.executeWithoutResult(s -> {
            store.markSync(tenant, failure == null, failure);
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("passwordMinLength", policy.passwordMinLength());
            detail.put("sessionIdleMinutes", policy.sessionIdleMinutes());
            if (failure != null) {
                detail.put("error", failure);
            }
            store.action(tenant, "POLICY_PUSHED", null, actor, failure == null ? "DONE" : "FAILED", detail);
        });
    }

    private static PolicyView view(StoredPolicy p, Set<String> privileged) {
        return new PolicyView(p.policy(), p.version(), false, p.syncStatus(), p.syncedAt(), p.syncError(), privileged);
    }

    // ------------------------------------------------------------------ sessions

    /** Admin force-logout of one user (US-SAAS-025). */
    public LogoutResult forceLogout(UUID userAccountId) {
        DirectoryUser user = linkedUser(userAccountId);
        int ended = call(() -> idp.logout(user.identityId()));
        log(user.userAccountId(), "FORCE_LOGOUT_USER", Map.of("sessionsEnded", ended));
        return new LogoutResult(userAccountId, ended);
    }

    /** Admin force-logout of every user of the tenant (US-SAAS-025, e.g. after an incident). */
    public TenantLogoutResult forceLogoutTenant() {
        UUID tenant = tenant();
        int users = call(() -> idp.logoutTenant(tenant));
        log(null, "FORCE_LOGOUT_TENANT", Map.of("usersLoggedOut", users));
        return new TenantLogoutResult(users);
    }

    /**
     * My account's security state (US-SAAS-054): login mode, password / MFA enrolment, whether MFA is required, and
     * the open sessions, with the one of this request marked ({@code sid} claim of the token).
     */
    public record MyIdentity(UUID identityId, String loginMode, boolean hasPassword, boolean mfaEnrolled,
            boolean mfaRequired, List<MySession> sessions) {
    }

    public record MySession(String id, String ipAddress, Instant started, Instant lastAccess, List<String> clients,
            boolean current) {
    }

    public MyIdentity me() {
        UUID identity = myIdentity();
        IdentityProvider.IdentityState state = call(() -> idp.state(identity))
                .orElseThrow(() -> ApiException.notFound("Identity", identity));
        String current = currentSessionId();
        List<MySession> sessions = call(() -> idp.sessions(identity)).stream()
                .map(x -> new MySession(x.id(), x.ipAddress(), x.started(), x.lastAccess(), x.clients(),
                        x.id().equals(current)))
                .toList();
        return new MyIdentity(identity, state.loginMode().name(), state.hasPassword(), state.mfaEnrolled(),
                state.mfaRequired(), sessions);
    }

    /** Ends one of my own sessions (e.g. a forgotten device); 404 when it is not mine. */
    public MyIdentity endMySession(String sessionId) {
        UUID identity = myIdentity();
        if (!call(() -> idp.endSession(identity, sessionId))) {
            throw ApiException.notFound("Session", sessionId);
        }
        log(TenantContext.current().userAccountId(), "LOGOUT_SESSION", Map.of("sessionsEnded", 1));
        return me();
    }

    private static UUID myIdentity() {
        TenantContext ctx = TenantContext.current();
        if (ctx.identityId() == null) {
            throw ApiException.unprocessable("no-identity", "The session has no identity");
        }
        return UUID.fromString(ctx.identityId());
    }

    private static String currentSessionId() {
        var auth = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        if (auth instanceof org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken t) {
            return t.getToken().getClaimAsString("sid");
        }
        return null;
    }

    /** The user's own "log out everywhere" (US-SAAS-025). */
    public LogoutResult logoutEverywhere() {
        TenantContext ctx = TenantContext.current();
        if (ctx.identityId() == null) {
            throw ApiException.unprocessable("no-identity", "The session has no identity to log out");
        }
        UUID identity = UUID.fromString(ctx.identityId());
        int ended = call(() -> idp.logout(identity));
        log(ctx.userAccountId(), "LOGOUT_EVERYWHERE", Map.of("sessionsEnded", ended));
        return new LogoutResult(ctx.userAccountId(), ended);
    }

    // ------------------------------------------------------------------ MFA

    /** Admin MFA reset with step-up (US-SAAS-023): the user enrols again at next login when MFA is required. */
    public void resetMfa(UUID userAccountId) {
        String evidence = stepUp.require();
        DirectoryUser user = linkedUser(userAccountId);
        call(() -> {
            idp.resetMfa(user.identityId());
            return 0;
        });
        log(user.userAccountId(), "MFA_RESET", Map.of("stepUp", evidence));
    }

    /** Re-applies MFA-by-role to every user now (US-SAAS-024). */
    public IdentitySyncService.Enforcement enforceMfa() {
        UUID actor = TenantContext.current().userAccountId();
        return call(() -> sync.enforceAll(actor));
    }

    // ------------------------------------------------------------------ helpers

    private DirectoryUser linkedUser(UUID userAccountId) {
        DirectoryUser user = directory.find(tenant(), userAccountId)
                .orElseThrow(() -> ApiException.notFound("User", userAccountId));
        if (user.identityId() == null) {
            throw ApiException.unprocessable("no-identity", "The user has no sign-in identity yet");
        }
        return user;
    }

    private void log(UUID target, String action, Map<String, ?> detail) {
        UUID tenant = tenant();
        UUID actor = TenantContext.current().userAccountId();
        tx.executeWithoutResult(s -> store.action(tenant, action, target, actor, "DONE", detail));
    }

    static <T> T call(Supplier<T> op) {
        try {
            return op.get();
        } catch (ApiException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "identity-provider-unavailable",
                    "The identity provider did not complete the request; retry later", Map.of());
        }
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }
}
