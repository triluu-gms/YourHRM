package vn.yourhrm.saas.internal.application.identity;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.saas.internal.domain.identity.IdentityProvider;
import vn.yourhrm.saas.internal.domain.identity.SsoConnection;
import vn.yourhrm.saas.internal.domain.identity.SsoConnection.MatchClaim;
import vn.yourhrm.saas.internal.domain.identity.SsoConnection.Preset;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.saas.internal.infra.identity.IdentityStore;
import vn.yourhrm.saas.internal.infra.identity.SsoStore;
import vn.yourhrm.saas.internal.infra.identity.SsoStore.StoredConnection;
import vn.yourhrm.saas.internal.infra.identity.SsoStore.StoredPolicy;
import vn.yourhrm.shared.auth.api.spi.TenantUserDirectory;
import vn.yourhrm.shared.auth.api.spi.TenantUserDirectory.DirectoryUser;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.tenancy.TenantRealms;

/**
 * Tenant SSO (BR-SAAS-040 Google Workspace / Microsoft Entra ID, BR-SAAS-041 any OIDC / SAML 2.0 IdP): the tenant
 * admin defines connections (step-up), SaaS stores them without any secret and pushes each one to Keycloak as an
 * identity-provider broker (the tenant's dedicated realm, or the shared realm linked to the tenant's Organization so
 * users of the e-mail domains are redirected to their IdP); claim mappers fill e-mail / UPN / employee code; with JIT
 * link the first SSO sign-in links to the existing user (first-broker-login flow
 * {@code yhrm.saas.identity.sso.first-broker-login-flow}). "SSO only" per role ({@code saas.sso_policy}) marks those
 * users {@code yhrm_sso_only} in Keycloak. Keycloak is called after the change is stored; a failure leaves the
 * connection {@code FAILED} (retry with {@link #push}). Every push is in {@code saas.identity_action} (row-audited).
 */
@Service
public class SsoService {

    private static final Logger log = LoggerFactory.getLogger(SsoService.class);
    /** Core's owner role (string: SaaS does not depend on Core). */
    static final String TENANT_OWNER = "TENANT_OWNER";

    /** What the admin sends; {@code clientSecret} goes to Keycloak only (null on update = keep). */
    public record ConnectionRequest(String alias, Preset preset, String displayName, String issuer, String clientId,
            String clientSecret, String entraTenant, String authorizationUrl, String tokenUrl, String jwksUrl,
            String samlEntityId, String samlSsoUrl, String samlSigningCert, MatchClaim matchClaim, String claimName,
            List<String> emailDomains, Boolean jitLink, Boolean enabled) {

        SsoConnection connection(String alias) {
            return new SsoConnection(alias == null ? null : alias.strip().toLowerCase(Locale.ROOT), preset,
                    displayName, issuer, clientId, entraTenant, authorizationUrl, tokenUrl, jwksUrl, samlEntityId,
                    samlSsoUrl, samlSigningCert, matchClaim, claimName, emailDomains, !Boolean.FALSE.equals(jitLink),
                    Boolean.TRUE.equals(enabled));
        }
    }

    /** A connection as the admin sees it, with the URL to register at the IdP. */
    public record ConnectionView(UUID id, String brokerAlias, SsoConnection connection, boolean clientSecretSet,
            String syncStatus, String syncError, Instant syncedAt, int version, String redirectUri) {
    }

    public record PolicyRequest(List<String> ssoOnlyRoleCodes, Boolean ownerPasswordKept, Integer version) {
    }

    public record PolicyView(List<String> ssoOnlyRoleCodes, boolean ownerPasswordKept, int version,
            int enabledConnections) {
    }

    public record Enforcement(int users, int ssoOnly) {
    }

    private final SsoStore store;
    private final IdentityStore actions;
    private final IdentityProvider idp;
    private final TenantUserDirectory directory;
    private final TenantRealms realms;
    private final StepUp stepUp;
    private final TransactionTemplate tx;
    private final String keycloakBase;
    private final String sharedRealm;
    private final String firstLoginFlow;

    SsoService(SsoStore store, IdentityStore actions, IdentityProvider idp, TenantUserDirectory directory,
            TenantRealms realms, StepUp stepUp, @Qualifier(SaasDb.TX) PlatformTransactionManager tm,
            @Value("${yhrm.saas.identity.keycloak.base-url:}") String keycloakBase,
            @Value("${yhrm.saas.identity.keycloak.realm:yourhrm}") String sharedRealm,
            @Value("${yhrm.saas.identity.sso.first-broker-login-flow:yhrm sso link existing}") String firstLoginFlow) {
        this.store = store;
        this.actions = actions;
        this.idp = idp;
        this.directory = directory;
        this.realms = realms;
        this.stepUp = stepUp;
        this.tx = new TransactionTemplate(tm);
        this.keycloakBase = keycloakBase == null ? "" : keycloakBase.replaceAll("/+$", "");
        this.sharedRealm = sharedRealm;
        this.firstLoginFlow = firstLoginFlow;
    }

    // ------------------------------------------------------------------ connections

    public List<ConnectionView> list() {
        UUID tenant = tenant();
        return tx.execute(s -> store.list(tenant)).stream().map(c -> view(tenant, c)).toList();
    }

    public ConnectionView create(ConnectionRequest r) {
        stepUp.require();
        UUID tenant = tenant();
        SsoConnection c = validated(r, r == null ? null : r.alias(), true);
        UUID actor = TenantContext.current().userAccountId();
        String broker = brokerAlias(tenant, c.alias());
        UUID id = tx.execute(s -> {
            if (store.aliasTaken(tenant, c.alias())) {
                throw ApiException.conflict("sso-alias-taken", "An SSO connection " + c.alias() + " exists already");
            }
            return store.insert(tenant, broker, c, !blank(r.clientSecret()), actor);
        });
        return push(tenant, id, r.clientSecret(), actor);
    }

    public ConnectionView update(UUID id, int version, ConnectionRequest r) {
        stepUp.require();
        UUID tenant = tenant();
        UUID actor = TenantContext.current().userAccountId();
        tx.executeWithoutResult(s -> {
            StoredConnection current = store.find(tenant, id, true)
                    .orElseThrow(() -> ApiException.notFound("SSO connection", id));
            if (current.version() != version) {
                throw ApiException.conflict("stale-version", "The SSO connection was changed; reload and retry");
            }
            SsoConnection c = validated(r, current.connection().alias(), !current.clientSecretSet());
            if (!c.enabled() && current.connection().enabled()) {
                requireAnotherEnabled(tenant, id);
            }
            store.update(tenant, id, c, current.clientSecretSet() || !blank(r.clientSecret()), actor);
        });
        return push(tenant, id, r.clientSecret(), actor);
    }

    /** Pushes the stored connection to Keycloak again (after a failure); the secret stays as Keycloak has it. */
    public ConnectionView push(UUID id) {
        UUID tenant = tenant();
        return push(tenant, id, null, TenantContext.current().userAccountId());
    }

    public void delete(UUID id) {
        stepUp.require();
        UUID tenant = tenant();
        UUID actor = TenantContext.current().userAccountId();
        StoredConnection c = tx.execute(s -> store.find(tenant, id, true)
                .orElseThrow(() -> ApiException.notFound("SSO connection", id)));
        if (c.connection().enabled()) {
            tx.executeWithoutResult(s -> requireAnotherEnabled(tenant, id));
        }
        idp.removeBroker(tenant, c.brokerAlias());
        tx.executeWithoutResult(s -> {
            store.delete(tenant, id);
            actions.action(tenant, "SSO_CONNECTION_REMOVED", null, actor, "DONE",
                    Map.of("alias", c.connection().alias(), "brokerAlias", c.brokerAlias()));
        });
    }

    private ConnectionView push(UUID tenant, UUID id, String clientSecret, UUID actor) {
        StoredConnection c = tx.execute(s -> store.find(tenant, id, false)).orElseThrow();
        String error = null;
        try {
            idp.upsertBroker(tenant, c.connection().toBroker(c.brokerAlias(), firstLoginFlow), clientSecret);
        } catch (RuntimeException e) {
            error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            log.warn("SSO connection {} of tenant {} could not be pushed: {}", c.connection().alias(), tenant, error);
        }
        String failure = error;
        tx.executeWithoutResult(s -> {
            store.markSync(tenant, id, failure == null ? "SYNCED" : "FAILED", failure);
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("alias", c.connection().alias());
            d.put("preset", c.connection().preset().name());
            d.put("enabled", c.connection().enabled());
            d.put("matchClaim", c.connection().matchClaim().name());
            d.put("secretChanged", !blank(clientSecret));
            if (failure != null) {
                d.put("error", failure);
            }
            actions.action(tenant, "SSO_CONNECTION_PUSHED", null, actor, failure == null ? "DONE" : "FAILED", d);
        });
        return view(tenant, tx.execute(s -> store.find(tenant, id, false)).orElseThrow());
    }

    // ------------------------------------------------------------------ "SSO only" groups

    public PolicyView policy() {
        UUID tenant = tenant();
        return tx.execute(s -> policyView(tenant));
    }

    public PolicyView updatePolicy(PolicyRequest r) {
        stepUp.require();
        UUID tenant = tenant();
        UUID actor = TenantContext.current().userAccountId();
        List<String> roles = r == null || r.ssoOnlyRoleCodes() == null ? List.of()
                : List.copyOf(new LinkedHashSet<>(r.ssoOnlyRoleCodes().stream().filter(x -> x != null && !x.isBlank())
                        .map(String::strip).toList()));
        boolean ownerKept = r == null || !Boolean.FALSE.equals(r.ownerPasswordKept());
        tx.executeWithoutResult(s -> {
            StoredPolicy current = store.policy(tenant);
            if (r != null && r.version() != null && r.version() != current.version()) {
                throw ApiException.conflict("stale-version", "The SSO policy was changed; reload and retry");
            }
            if (!roles.isEmpty() && usableConnections(tenant) == 0) {
                throw ApiException.unprocessable("sso-connection-required",
                        "\"SSO only\" needs an enabled SSO connection that reached Keycloak");
            }
            store.savePolicy(tenant, roles, ownerKept, actor);
        });
        enforceAll(actor);
        return policy();
    }

    /** Marks every linked user SSO-only or not in Keycloak from the policy (idempotent). */
    public Enforcement enforceAll(UUID actor) {
        UUID tenant = tenant();
        StoredPolicy policy = tx.execute(s -> store.policy(tenant));
        boolean anyConnection = Boolean.TRUE.equals(tx.execute(s -> usableConnections(tenant) > 0));
        int users = 0;
        int ssoOnly = 0;
        for (DirectoryUser u : directory.withIdentity(tenant)) {
            users++;
            boolean only = anyConnection && ssoOnly(u, policy);
            if (only) {
                ssoOnly++;
            }
            idp.setSsoOnly(u.identityId(), only);
        }
        int count = ssoOnly;
        int all = users;
        tx.executeWithoutResult(s -> actions.action(tenant, "SSO_ONLY_SET", null, actor, "DONE",
                Map.of("users", all, "ssoOnly", count, "roles", policy.ssoOnlyRoleCodes())));
        return new Enforcement(users, ssoOnly);
    }

    /** SSO only: an active user holding one of the roles; the owner keeps the password when the policy says so. */
    static boolean ssoOnly(DirectoryUser u, StoredPolicy policy) {
        if (!"ACTIVE".equals(u.status()) || policy.ssoOnlyRoleCodes().isEmpty()) {
            return false;
        }
        if (policy.ownerPasswordKept() && u.roleCodes().contains(TENANT_OWNER)) {
            return false;
        }
        return u.roleCodes().stream().anyMatch(policy.ssoOnlyRoleCodes()::contains);
    }

    // ------------------------------------------------------------------ helpers

    private SsoConnection validated(ConnectionRequest r, String alias, boolean secretNeeded) {
        if (r == null) {
            throw ApiException.unprocessable("invalid-sso-connection", "The SSO connection is empty");
        }
        SsoConnection c = r.connection(alias);
        Map<String, String> v = new LinkedHashMap<>(c.violations());
        if (secretNeeded && c.preset() != null && SsoConnection.OIDC_PRESETS.contains(c.preset())
                && blank(r.clientSecret())) {
            v.put("clientSecret", "required");
        }
        if (!v.isEmpty()) {
            throw ApiException.unprocessable("invalid-sso-connection", "The SSO connection is not valid: " + v,
                    Map.of("violations", v));
        }
        return c;
    }

    /** Disabling or removing the last enabled connection is refused while "SSO only" groups exist. */
    private void requireAnotherEnabled(UUID tenant, UUID id) {
        StoredPolicy p = store.policy(tenant);
        long others = store.list(tenant).stream().filter(x -> !x.id().equals(id) && x.connection().enabled()).count();
        if (!p.ssoOnlyRoleCodes().isEmpty() && others == 0) {
            throw ApiException.conflict("sso-only-needs-connection",
                    "Users must sign in through SSO only; clear the \"SSO only\" groups first");
        }
    }

    private int usableConnections(UUID tenant) {
        return (int) store.list(tenant).stream()
                .filter(x -> x.connection().enabled() && "SYNCED".equals(x.syncStatus())).count();
    }

    private PolicyView policyView(UUID tenant) {
        StoredPolicy p = store.policy(tenant);
        int enabled = (int) store.list(tenant).stream().filter(x -> x.connection().enabled()).count();
        return new PolicyView(p.ssoOnlyRoleCodes(), p.ownerPasswordKept(), p.version(), enabled);
    }

    /** Keycloak alias, unique platform-wide: the random tail of the tenant id + the tenant's alias. */
    static String brokerAlias(UUID tenant, String alias) {
        String t = tenant.toString().replace("-", "");
        return "t" + t.substring(t.length() - 12) + "-" + alias;
    }

    private ConnectionView view(UUID tenant, StoredConnection c) {
        String realm = realms == null ? sharedRealm : realms.dedicatedRealm(tenant).orElse(sharedRealm);
        String redirect = keycloakBase + "/realms/" + realm + "/broker/" + c.brokerAlias() + "/endpoint";
        return new ConnectionView(c.id(), c.brokerAlias(), c.connection(), c.clientSecretSet(), c.syncStatus(),
                c.syncError(), c.syncedAt(), c.version(), redirect);
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }
}
