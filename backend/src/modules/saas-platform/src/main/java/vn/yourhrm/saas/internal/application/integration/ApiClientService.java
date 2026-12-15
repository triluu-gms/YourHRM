package vn.yourhrm.saas.internal.application.integration;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.saas.internal.domain.integration.ApiScopes;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.saas.internal.infra.SaasTransactional;
import vn.yourhrm.saas.internal.infra.integration.ApiClientStore;
import vn.yourhrm.saas.internal.infra.integration.ApiClientStore.Client;
import vn.yourhrm.saas.internal.infra.integration.ApiClientStore.Credential;
import vn.yourhrm.saas.internal.infra.integration.ApiClientStore.Usage;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.PlatformContext;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * API clients of a tenant (BR-SAAS-056): the Tenant Admin creates an API key or an OAuth 2.0 client-credentials client
 * with scopes per resource (read; {@code webhooks:write} for subscriptions), an optional legal-entity restriction,
 * per-client rate limits and an expiry. Rotation issues a new secret and keeps the old one valid for
 * {@code yhrm.saas.api.rotation-grace} (D-dev4-02, 24 h); revocation is immediate. Every change is row-audited
 * ({@code audit.audit_event}); usage is counted per client and day.
 *
 * <p>Credential providers (PM decision D-dev4-01): KEYCLOAK (production) — each secret generation is a Keycloak
 * confidential client ({@link ApiClientIdentity}); YourHRM stores no secret and no hash; the token endpoint
 * {@code POST /api/public/oauth/token} and API keys {@code <clientId>.<secret>} are exchanged at Keycloak for a JWT
 * (lifespan {@code yhrm.saas.api.token-ttl}, 15 min) that is verified against the realm's JWKS, and every request
 * also checks the client's status (cached 30 s, evicted on change) so a revocation stops a still-signed token. LOCAL
 * (dev / tests only, start-up refuses it under a production profile) — the secret is 256 random bits kept as its
 * SHA-256 and the token is opaque. Both resolve to an {@link ApiCaller}.
 */
@Service
public class ApiClientService {

    public static final String KIND_API_KEY = "API_KEY";
    public static final String KIND_OAUTH = "OAUTH_CLIENT";

    public record NewClient(String name, String description, String kind, List<String> scopes,
            List<UUID> legalEntityIds, Integer rateLimitPerMinute, Integer dailyQuota, Instant expiresAt) {
    }

    public record Change(String name, String description, List<String> scopes, List<UUID> legalEntityIds,
            Integer rateLimitPerMinute, Integer dailyQuota, Instant expiresAt) {
    }

    /** A client with its usage today and over the last 30 days. */
    public record ClientView(Client client, boolean expired, long requestsToday, long requests30d, long errors30d,
            long throttled30d, Instant lastUsedAt) {
    }

    /**
     * The one-time answer of a create / rotate: {@code secret} (and for an API key the full {@code apiKey}) is never
     * shown again.
     */
    public record Issued(ClientView client, String clientId, String secret, String apiKey) {
    }

    public record Token(String accessToken, String tokenType, long expiresIn, String scope) {
    }

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int MAX_CLIENTS = 50;

    private final ApiClientStore store;
    private final BusinessClock clock;
    private final TransactionTemplate tx;
    private final Duration tokenTtl;
    private final Duration rotationGrace;
    private final ApiClientIdentity identity;
    private final ApiClientStatusCache statusCache;
    private final vn.yourhrm.saas.internal.application.cache.CacheInvalidationBus cacheBus;
    private final com.github.benmanes.caffeine.cache.Cache<String, ApiClientIdentity.AccessToken> keyTokens =
            com.github.benmanes.caffeine.cache.Caffeine.newBuilder().maximumSize(10_000)
                    .expireAfterWrite(Duration.ofMinutes(5)).build();

    public ApiClientService(ApiClientStore store, BusinessClock clock,
            @Qualifier(SaasDb.TX) PlatformTransactionManager tm,
            @Value("${yhrm.saas.api.token-ttl:15m}") Duration tokenTtl,
            @Value("${yhrm.saas.api.rotation-grace:24h}") Duration rotationGrace,
            org.springframework.beans.factory.ObjectProvider<ApiClientIdentity> identity,
            ApiClientStatusCache statusCache,
            vn.yourhrm.saas.internal.application.cache.CacheInvalidationBus cacheBus) {
        this.identity = identity.getIfAvailable();
        this.statusCache = statusCache;
        this.cacheBus = cacheBus;
        this.store = store;
        this.clock = clock;
        this.tx = new TransactionTemplate(tm);
        this.tokenTtl = tokenTtl;
        this.rotationGrace = rotationGrace;
    }

    // ---------------------------------------------------------------- Tenant Admin

    @SaasTransactional(readOnly = true)
    public List<ClientView> list() {
        LocalDate today = clock.today();
        Map<UUID, List<Usage>> usage = store.usage(null, today.minusDays(29)).stream()
                .collect(Collectors.groupingBy(Usage::apiClientId));
        return store.list().stream().map(c -> view(c, usage.getOrDefault(c.id(), List.of()), today)).toList();
    }

    @SaasTransactional(readOnly = true)
    public ClientView get(UUID id) {
        Client c = store.find(id, false).orElseThrow(() -> ApiException.notFound("API client", id));
        return view(c, store.usage(id, clock.today().minusDays(29)), clock.today());
    }

    @SaasTransactional(readOnly = true)
    public List<Usage> usage(UUID id, int days) {
        store.find(id, false).orElseThrow(() -> ApiException.notFound("API client", id));
        return store.usage(id, clock.today().minusDays(Math.max(1, Math.min(days, 90)) - 1L));
    }

    @SaasTransactional
    public Issued create(NewClient n) {
        if (n == null) {
            throw ApiException.unprocessable("invalid-request", "A body is required");
        }
        String kind = n.kind() == null ? KIND_API_KEY : n.kind();
        if (!KIND_API_KEY.equals(kind) && !KIND_OAUTH.equals(kind)) {
            throw ApiException.unprocessable("invalid-kind", "kind is API_KEY or OAUTH_CLIENT");
        }
        List<String> scopes = validScopes(n.scopes());
        validate(n.name(), n.rateLimitPerMinute(), n.dailyQuota(), n.expiresAt());
        if (store.list().stream().filter(c -> "ACTIVE".equals(c.status())).count() >= MAX_CLIENTS) {
            throw ApiException.conflict("too-many-api-clients", "A tenant may hold at most " + MAX_CLIENTS
                    + " active API clients");
        }
        TenantContext ctx = TenantContext.current();
        UUID id = Ids.newId();
        String clientId = (KIND_API_KEY.equals(kind) ? "yhk_" : "yhc_") + HexFormat.of().formatHex(random(12));
        if (identity != null) {
            ApiClientIdentity.Generation g = identity.register(ctx.tenantId(), clientId, n.name().strip(), tokenTtl);
            try {
                store.insertKeycloak(ctx.tenantId(), id, n.name().strip(), blankToNull(n.description()), kind,
                        clientId, g.realm(), g.clientUuid(), g.idpClientId(), scopes, distinct(n.legalEntityIds()),
                        n.rateLimitPerMinute(), n.dailyQuota(), n.expiresAt(), ctx.userAccountId());
            } catch (RuntimeException e) {
                identity.delete(g.realm(), g.clientUuid());        // no orphan client in Keycloak
                throw e;
            }
            return new Issued(get(id), clientId, g.secret(), KIND_API_KEY.equals(kind) ? clientId + "." + g.secret()
                    : null);
        }
        String secret = newSecret();
        store.insert(ctx.tenantId(), id, n.name().strip(), blankToNull(n.description()), kind, clientId,
                sha256(secret), last4(secret), scopes, distinct(n.legalEntityIds()), n.rateLimitPerMinute(),
                n.dailyQuota(), n.expiresAt(), ctx.userAccountId());
        ClientView v = get(id);
        return new Issued(v, clientId, secret, KIND_API_KEY.equals(kind) ? clientId + "." + secret : null);
    }

    @SaasTransactional
    public ClientView update(UUID id, Change ch) {
        Client c = active(id);
        if (ch == null) {
            throw ApiException.unprocessable("invalid-request", "A body is required");
        }
        String name = ch.name() == null ? c.name() : ch.name();
        validate(name, ch.rateLimitPerMinute(), ch.dailyQuota(), ch.expiresAt());
        store.update(id, name.strip(), ch.description() == null ? c.description() : blankToNull(ch.description()),
                ch.scopes() == null ? c.scopes() : validScopes(ch.scopes()),
                ch.legalEntityIds() == null ? c.legalEntityIds() : distinct(ch.legalEntityIds()),
                ch.rateLimitPerMinute(), ch.dailyQuota(), ch.expiresAt(), TenantContext.current().userAccountId());
        changed();
        return get(id);
    }

    /** A new secret; the previous one stays valid for the grace window unless {@code immediate}. */
    @SaasTransactional
    public Issued rotate(UUID id, boolean immediate) {
        Client c = active(id);
        if ("KEYCLOAK".equals(c.credentialProvider())) {
            ApiClientStore.IdpClients old = store.idpClients(id).orElseThrow();
            ApiClientIdentity.Generation g = requireIdentity().register(c.tenantId(), c.clientId(), c.name(),
                    tokenTtl);
            if (old.previousClientUuid() != null) {
                identity.delete(old.realm(), old.previousClientUuid());   // only one generation in grace
            }
            store.rotateKeycloak(id, g.clientUuid(), g.idpClientId(), immediate ? null : clock.now().plus(rotationGrace),
                    TenantContext.current().userAccountId());
            if (immediate) {
                identity.delete(old.realm(), old.clientUuid());
            }
            changed();
            return new Issued(get(id), c.clientId(), g.secret(),
                    KIND_API_KEY.equals(c.kind()) ? c.clientId() + "." + g.secret() : null);
        }
        String secret = newSecret();
        store.rotate(id, sha256(secret), last4(secret), immediate ? null : clock.now().plus(rotationGrace),
                TenantContext.current().userAccountId());
        ClientView v = get(id);
        return new Issued(v, c.clientId(), secret, KIND_API_KEY.equals(c.kind()) ? c.clientId() + "." + secret : null);
    }

    @SaasTransactional
    public ClientView revoke(UUID id, String reason) {
        active(id);
        if (reason == null || reason.isBlank()) {
            throw ApiException.unprocessable("reason-required", "A reason is required to revoke an API client");
        }
        Client c = store.find(id, false).orElseThrow();
        if ("KEYCLOAK".equals(c.credentialProvider())) {
            ApiClientStore.IdpClients idp = store.idpClients(id).orElseThrow();
            store.revokeKeycloak(id, reason.strip(), TenantContext.current().userAccountId());
            requireIdentity().delete(idp.realm(), idp.clientUuid());
            identity.delete(idp.realm(), idp.previousClientUuid());
        } else {
            store.revoke(id, reason.strip(), TenantContext.current().userAccountId());
        }
        changed();
        return get(id);
    }

    // ---------------------------------------------------------------- authentication (public API)

    /** An API key {@code <clientId>.<secret>}; empty when unknown, wrong, expired or revoked. */
    public Optional<ApiCaller> authenticateKey(String presented) {
        int dot = presented == null ? -1 : presented.indexOf('.');
        if (dot <= 0 || !presented.startsWith("yhk_")) {
            return Optional.empty();
        }
        String clientId = presented.substring(0, dot);
        if (!clientId.matches("^yhk_[a-f0-9]{24}$")) {
            return Optional.empty();
        }
        Optional<ApiClientStore.Idp> idp = platform(() -> store.idp(clientId));
        if (idp.isPresent() && "KEYCLOAK".equals(idp.get().provider())) {
            if (!KIND_API_KEY.equals(idp.get().kind())) {
                return Optional.empty();
            }
            String cacheKey = sha256(presented);
            ApiClientIdentity.AccessToken cached = keyTokens.getIfPresent(cacheKey);
            if (cached != null) {
                Optional<ApiCaller> c = authenticateJwt(cached.token());
                if (c.isPresent()) {
                    return c;
                }
                keyTokens.invalidate(cacheKey);
            }
            Optional<ApiClientIdentity.AccessToken> t = exchange(idp.get(), presented.substring(dot + 1));
            t.filter(x -> x.expiresInSeconds() > 60).ifPresent(x -> keyTokens.put(cacheKey, x));
            return t.flatMap(x -> authenticateJwt(x.token()));
        }
        return verify(clientId, presented.substring(dot + 1), KIND_API_KEY);
    }

    /**
     * A Keycloak access token (D-dev4-01): valid signature of an accepted realm, a known secret generation of an
     * ACTIVE, unexpired client of the token's own tenant ({@code tid}); a previous generation only within its grace
     * window. Scopes = the client's scopes (narrowed by the token's scope claim when it names API scopes).
     */
    public Optional<ApiCaller> authenticateJwt(String jwt) {
        if (identity == null || jwt == null || jwt.length() > 8192) {
            return Optional.empty();
        }
        Optional<ApiClientIdentity.Verified> v = identity.verify(jwt);
        if (v.isEmpty()) {
            return Optional.empty();
        }
        Optional<ApiClientStore.IdpOwner> owner = platform(() -> store.byIdpClient(v.get().idpClientId()));
        if (owner.isEmpty() || !owner.get().tenantId().equals(v.get().tenantId())) {
            return Optional.empty();
        }
        ApiClientStore.IdpOwner o = owner.get();
        if (!o.currentGeneration() && (o.previousValidUntil() == null || !o.previousValidUntil().isAfter(clock.now()))) {
            return Optional.empty();
        }
        return statusCache.get(o.tenantId(), o.id(), () -> inTenant(o.tenantId(), () -> store.find(o.id(), false)))
                .filter(this::usable).map(c -> {
                    ApiCaller caller = caller(c);
                    Set<String> named = new LinkedHashSet<>(v.get().scopes());
                    named.retainAll(caller.scopes());
                    if (named.isEmpty()) {
                        return caller;
                    }
                    return new ApiCaller(caller.tenantId(), caller.apiClientId(), caller.clientId(), caller.name(),
                            Set.copyOf(named), caller.legalEntityIds(), caller.rateLimitPerMinute(),
                            caller.dailyQuota());
                });
    }

    /** The current generation, else the previous one within its grace window (D-dev4-02). */
    private Optional<ApiClientIdentity.AccessToken> exchange(ApiClientStore.Idp idp, String secret) {
        if (!"ACTIVE".equals(idp.status()) || (idp.expiresAt() != null && !idp.expiresAt().isAfter(clock.now()))) {
            return Optional.empty();
        }
        Optional<ApiClientIdentity.AccessToken> t = requireIdentity().token(idp.realm(), idp.idpClientId(), secret);
        if (t.isEmpty() && idp.previousIdpClientId() != null && idp.previousValidUntil() != null
                && idp.previousValidUntil().isAfter(clock.now())) {
            t = identity.token(idp.realm(), idp.previousIdpClientId(), secret);
        }
        return t;
    }

    /** An opaque access token of the client-credentials grant. */
    public Optional<ApiCaller> authenticateToken(String token) {
        if (token == null || token.isBlank() || token.length() > 200) {
            return Optional.empty();
        }
        String bidx = sha256(token);
        Optional<ApiClientStore.TokenOwner> owner = platform(() -> store.tokenOwner(bidx));
        if (owner.isEmpty() || !owner.get().expiresAt().isAfter(clock.now())) {
            return Optional.empty();
        }
        return inTenant(owner.get().tenantId(), () -> store.find(owner.get().apiClientId(), false))
                .filter(this::usable).map(this::caller);
    }

    /** {@code grant_type=client_credentials}; {@code scope} narrows the client's scopes (space separated). */
    public Token issueToken(String clientId, String clientSecret, String scope) {
        Optional<ApiClientStore.Idp> idp = clientId == null || !clientId.matches("^yhc_[a-f0-9]{24}$")
                ? Optional.empty() : platform(() -> store.idp(clientId));
        if (idp.isPresent() && "KEYCLOAK".equals(idp.get().provider())) {
            ApiClientIdentity.AccessToken t = (KIND_OAUTH.equals(idp.get().kind()) && clientSecret != null
                    ? exchange(idp.get(), clientSecret) : Optional.<ApiClientIdentity.AccessToken>empty())
                    .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "invalid_client",
                            "Unknown client, wrong secret, or the client is revoked or expired"));
            ApiCaller caller = authenticateJwt(t.token()).orElseThrow(() -> new ApiException(
                    HttpStatus.UNAUTHORIZED, "invalid_client", "The client is revoked or expired"));
            if (scope != null && !scope.isBlank()
                    && !caller.scopes().containsAll(List.of(scope.strip().split("\\s+")))) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_scope",
                        "The client does not hold every requested scope");
            }
            // Keycloak tokens carry the client's scopes; narrowing by `scope` is not applied to them (documented)
            return new Token(t.token(), "Bearer", t.expiresInSeconds(), String.join(" ", new java.util.TreeSet<>(
                    caller.scopes())));
        }
        ApiCaller caller = verify(clientId, clientSecret, KIND_OAUTH)
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "invalid_client",
                        "Unknown client, wrong secret, or the client is revoked or expired"));
        Set<String> granted = new LinkedHashSet<>(caller.scopes());
        if (scope != null && !scope.isBlank()) {
            Set<String> asked = new LinkedHashSet<>(List.of(scope.strip().split("\\s+")));
            if (!granted.containsAll(asked)) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_scope",
                        "The client does not hold every requested scope");
            }
            granted = asked;
        }
        String token = "yht_" + Base64.getUrlEncoder().withoutPadding().encodeToString(random(32));
        Instant expires = clock.now().plus(tokenTtl);
        inTenant(caller.tenantId(), () -> {
            store.insertToken(caller.tenantId(), caller.apiClientId(), sha256(token), expires);
            return null;
        });
        return new Token(token, "Bearer", tokenTtl.toSeconds(), String.join(" ", granted));
    }

    private Optional<ApiCaller> verify(String clientId, String secret, String kind) {
        if (clientId == null || secret == null || !clientId.matches("^yh[kc]_[a-f0-9]{24}$")) {
            return Optional.empty();
        }
        Optional<Credential> cred = platform(() -> store.credential(clientId));
        if (cred.isEmpty() || !kind.equals(cred.get().kind()) || !"ACTIVE".equals(cred.get().status())) {
            return Optional.empty();
        }
        Credential c = cred.get();
        Instant now = clock.now();
        if (c.expiresAt() != null && !c.expiresAt().isAfter(now)) {
            return Optional.empty();
        }
        byte[] presented = sha256(secret).getBytes(StandardCharsets.US_ASCII);
        boolean current = MessageDigest.isEqual(presented, c.secretBidx().getBytes(StandardCharsets.US_ASCII));
        boolean previous = c.previousSecretBidx() != null && c.previousValidUntil() != null
                && c.previousValidUntil().isAfter(now)
                && MessageDigest.isEqual(presented, c.previousSecretBidx().getBytes(StandardCharsets.US_ASCII));
        if (!current && !previous) {
            return Optional.empty();
        }
        return inTenant(c.tenantId(), () -> store.find(c.id(), false)).filter(this::usable).map(this::caller);
    }

    private boolean usable(Client c) {
        return "ACTIVE".equals(c.status()) && (c.expiresAt() == null || c.expiresAt().isAfter(clock.now()));
    }

    private ApiCaller caller(Client c) {
        return new ApiCaller(c.tenantId(), c.id(), c.clientId(), c.name(), Set.copyOf(c.scopes()),
                Set.copyOf(c.legalEntityIds()), c.rateLimitPerMinute(), c.dailyQuota());
    }

    // ---------------------------------------------------------------- helpers

    private ApiClientIdentity requireIdentity() {
        if (identity == null) {
            throw new IllegalStateException("This API client lives in Keycloak but no Keycloak adapter is configured");
        }
        return identity;
    }

    /** Evicts the status cache of the bound tenant here and on every instance (revocation is immediate). */
    private void changed() {
        UUID tenant = TenantContext.current().tenantId();
        statusCache.evict(tenant);
        cacheBus.broadcast(new vn.yourhrm.saas.internal.application.cache.CacheInvalidation(
                vn.yourhrm.saas.internal.application.cache.CacheInvalidation.Kind.API_CLIENTS, tenant));
    }

    public boolean keycloak() {
        return identity != null;
    }

    private Client active(UUID id) {
        Client c = store.find(id, true).orElseThrow(() -> ApiException.notFound("API client", id));
        if (!"ACTIVE".equals(c.status())) {
            throw ApiException.conflict("api-client-revoked", "The API client is revoked");
        }
        return c;
    }

    private ClientView view(Client c, List<Usage> usage, LocalDate today) {
        long req = 0;
        long err = 0;
        long thr = 0;
        long todayReq = 0;
        Instant last = null;
        for (Usage u : usage) {
            req += u.requests();
            err += u.errors();
            thr += u.throttled();
            if (u.date().equals(today)) {
                todayReq = u.requests();
            }
            if (u.lastUsedAt() != null && (last == null || u.lastUsedAt().isAfter(last))) {
                last = u.lastUsedAt();
            }
        }
        boolean expired = c.expiresAt() != null && !c.expiresAt().isAfter(clock.now());
        return new ClientView(c, expired, todayReq, req, err, thr, last);
    }

    private static List<String> validScopes(List<String> scopes) {
        if (scopes == null || scopes.isEmpty()) {
            throw ApiException.unprocessable("scopes-required", "At least one scope is required");
        }
        Set<String> unknown = ApiScopes.unknown(scopes);
        if (!unknown.isEmpty()) {
            throw ApiException.unprocessable("unknown-scope", "Unknown scopes: " + unknown,
                    Map.of("scopes", List.copyOf(unknown)));
        }
        return List.copyOf(new LinkedHashSet<>(scopes));
    }

    private void validate(String name, Integer perMinute, Integer daily, Instant expiresAt) {
        if (name == null || name.isBlank() || name.strip().length() > 120) {
            throw ApiException.unprocessable("name-required", "A name of at most 120 characters is required");
        }
        if ((perMinute != null && perMinute <= 0) || (daily != null && daily <= 0)) {
            throw ApiException.unprocessable("invalid-limit", "Rate limits must be positive");
        }
        if (expiresAt != null && !expiresAt.isAfter(clock.now())) {
            throw ApiException.unprocessable("invalid-expiry", "The expiry must be in the future");
        }
    }

    private static List<UUID> distinct(List<UUID> ids) {
        return ids == null ? List.of() : List.copyOf(new LinkedHashSet<>(ids));
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    private static byte[] random(int bytes) {
        byte[] b = new byte[bytes];
        RANDOM.nextBytes(b);
        return b;
    }

    private static String newSecret() {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(random(32));
    }

    private static String last4(String secret) {
        return secret.substring(secret.length() - 4);
    }

    public static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private <T> T platform(java.util.concurrent.Callable<T> op) {
        try {
            return PlatformContext.call("public-api-auth", () -> tx.execute(st -> call(op)));
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private <T> T inTenant(UUID tenantId, java.util.concurrent.Callable<T> op) {
        try {
            return TenantContext.callWith(new TenantContext(tenantId, null, "api-client", null, null),
                    () -> tx.execute(st -> call(op)));
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static <T> T call(java.util.concurrent.Callable<T> op) {
        try {
            return op.call();
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
