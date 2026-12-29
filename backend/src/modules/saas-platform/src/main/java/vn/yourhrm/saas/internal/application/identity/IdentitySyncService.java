package vn.yourhrm.saas.internal.application.identity;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import vn.yourhrm.saas.internal.domain.identity.IdentityPolicy;
import vn.yourhrm.saas.internal.domain.identity.IdentityProvider;
import vn.yourhrm.saas.internal.domain.identity.IdentityProvider.IdentityState;
import vn.yourhrm.saas.internal.domain.identity.IdentityProvider.LoginMode;
import vn.yourhrm.saas.internal.infra.SaasTransactional;
import vn.yourhrm.saas.internal.infra.identity.IdentityStore;
import vn.yourhrm.saas.internal.infra.identity.SsoStore;
import vn.yourhrm.shared.auth.api.spi.PersonalEmails;
import vn.yourhrm.shared.auth.api.spi.TenantUserDirectory;
import vn.yourhrm.shared.auth.api.spi.TenantUserDirectory.DirectoryUser;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Keeps a tenant user's Keycloak identity in line with Core (ADR-0005 decision 6, CO-06):
 * <ul>
 *   <li><b>Login follows the Core user status</b> (BR-SAAS-043/045, US-SAAS-026): DEACTIVATED / LOCKED disable the
 *       login and end every session; FORMER_EMPLOYEE ends every session and switches to e-mail OTP to the personal
 *       e-mail recorded at offboarding (OD-8, US-SAAS-027), or disables login when there is none (HR hands out the
 *       documents); ACTIVE (rehire, reactivation) restores normal password login.</li>
 *   <li><b>MFA by role</b> (BR-SAAS-039, US-SAAS-024): MFA is required for holders of Core's privileged roles, the
 *       tenant's extra roles and, if the tenant says so, every ESS user; the identity's conditional-MFA flag is set or
 *       cleared accordingly (enrolment is then required at the next login).</li>
 * </ul>
 * Every change made in Keycloak is logged in {@code saas.identity_action} (row-audited into Core's audit store).
 * Idempotent: a no-op when Keycloak already matches.
 */
@Service
public class IdentitySyncService {

    private static final Logger log = LoggerFactory.getLogger(IdentitySyncService.class);

    /** Result of a tenant-wide MFA enforcement. */
    public record Enforcement(int users, int required, int changed) {
    }

    private final IdentityProvider idp;
    private final TenantUserDirectory directory;
    private final ObjectProvider<PersonalEmails> personalEmails;
    private final IdentityStore store;
    private final SsoStore sso;
    private final ObjectProvider<SsoService> ssoService;

    IdentitySyncService(IdentityProvider idp, TenantUserDirectory directory, ObjectProvider<PersonalEmails> personalEmails,
            IdentityStore store, SsoStore sso, ObjectProvider<SsoService> ssoService) {
        this.ssoService = ssoService;
        this.idp = idp;
        this.directory = directory;
        this.personalEmails = personalEmails;
        this.store = store;
        this.sso = sso;
    }

    /** The tenant's policy, or the product defaults. */
    @SaasTransactional(readOnly = true)
    public IdentityPolicy policy() {
        return store.policy(tenant()).map(IdentityStore.StoredPolicy::policy).orElseGet(IdentityPolicy::defaults);
    }

    /** Applies status and MFA for one user. @return true when something changed in Keycloak */
    @SaasTransactional
    public boolean syncUser(UUID userAccountId, UUID actor) {
        UUID tenant = tenant();
        Optional<DirectoryUser> user = directory.find(tenant, userAccountId);
        if (user.isEmpty() || user.get().identityId() == null) {
            return false;
        }
        IdentityPolicy policy = policy();
        boolean changed = sync(tenant, user.get(), policy, directory.mfaRequiredRoleCodes(tenant), actor);
        // "SSO only" groups (BR-SAAS-041) follow role and status changes too; tenants without the policy are untouched
        SsoStore.StoredPolicy ssoPolicy = sso.policy(tenant);
        if (!ssoPolicy.ssoOnlyRoleCodes().isEmpty()) {
            boolean anyConnection = sso.list(tenant).stream()
                    .anyMatch(c -> c.connection().enabled() && "SYNCED".equals(c.syncStatus()));
            idp.setSsoOnly(user.get().identityId(), anyConnection && SsoService.ssoOnly(user.get(), ssoPolicy));
            // D-dev3-09: the last local admin with MFA disabled or demoted: warn, never block Core
            ssoService.getObject().warnWithoutLocalAdmin(tenant, actor);
        }
        return changed;
    }

    /** Re-applies MFA-by-role (and status) to every user linked to an identity (policy or role matrix change). */
    @SaasTransactional
    public Enforcement enforceAll(UUID actor) {
        UUID tenant = tenant();
        IdentityPolicy policy = policy();
        Set<String> privileged = directory.mfaRequiredRoleCodes(tenant);
        int users = 0;
        int required = 0;
        int changed = 0;
        for (DirectoryUser u : directory.withIdentity(tenant)) {
            users++;
            if (mfaRequired(u, policy, privileged)) {
                required++;
            }
            if (sync(tenant, u, policy, privileged, actor)) {
                changed++;
            }
        }
        return new Enforcement(users, required, changed);
    }

    static boolean mfaRequired(DirectoryUser u, IdentityPolicy policy, Set<String> privileged) {
        return "ACTIVE".equals(u.status()) && policy.mfaRequired(u.roleCodes(), privileged, u.employmentId() != null);
    }

    private boolean sync(UUID tenant, DirectoryUser u, IdentityPolicy policy, Set<String> privileged, UUID actor) {
        Optional<IdentityState> found = idp.state(u.identityId());
        if (found.isEmpty()) {
            log.warn("User {} of tenant {} is linked to an identity Keycloak does not know", u.userAccountId(), tenant);
            return false;
        }
        IdentityState s = found.get();
        boolean changed = false;
        switch (u.status()) {
            case "DEACTIVATED", "LOCKED" -> {
                if (s.enabled() || s.activeSessions() > 0) {
                    idp.setEnabled(u.identityId(), false);
                    act(tenant, "LOGIN_DISABLED", u, actor, Map.of("status", u.status(),
                            "sessionsEnded", s.activeSessions()));
                    changed = true;
                }
            }
            case "FORMER_EMPLOYEE" -> {
                PersonalEmails emails = personalEmails.getIfAvailable();
                Optional<String> email = emails == null ? Optional.empty()
                        : emails.primaryPersonalEmail(tenant, u.personId());
                if (email.isEmpty()) {
                    if (s.enabled() || s.activeSessions() > 0) {
                        idp.setEnabled(u.identityId(), false);
                        act(tenant, "LEAVER_NO_EMAIL", u, actor, Map.of("sessionsEnded", s.activeSessions()));
                        changed = true;
                    }
                } else if (s.loginMode() != LoginMode.EMAIL_OTP || !s.enabled()) {
                    idp.switchToEmailOtp(u.identityId(), email.get());
                    act(tenant, "LOGIN_SWITCHED_TO_EMAIL_OTP", u, actor, Map.of("sessionsEnded", s.activeSessions()));
                    changed = true;
                }
            }
            case "ACTIVE" -> {
                if (s.loginMode() == LoginMode.EMAIL_OTP) {
                    idp.restorePasswordLogin(u.identityId(), u.email());
                    act(tenant, "LOGIN_RESTORED_PASSWORD", u, actor, Map.of());
                    changed = true;
                } else if (!s.enabled()) {
                    idp.setEnabled(u.identityId(), true);
                    act(tenant, "LOGIN_ENABLED", u, actor, Map.of());
                    changed = true;
                }
                boolean required = mfaRequired(u, policy, privileged);
                if (required != s.mfaRequired()) {
                    idp.setMfaRequired(u.identityId(), required);
                    act(tenant, "MFA_REQUIREMENT_SET", u, actor, Map.of("required", required,
                            "enrolled", s.mfaEnrolled()));
                    changed = true;
                }
                if (s.hasPassword()) {
                    store.markActivated(tenant, u.userAccountId());
                }
            }
            default -> {
                // INVITED: not activated yet; nothing to enforce.
            }
        }
        return changed;
    }

    private void act(UUID tenant, String action, DirectoryUser u, UUID actor, Map<String, ?> detail) {
        store.action(tenant, action, u.userAccountId(), actor, "DONE", new LinkedHashMap<>(detail));
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }
}
