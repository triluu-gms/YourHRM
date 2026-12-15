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
 * per-client rate limits and an expiry. The secret is 256 random bits, shown once, stored as its SHA-256 only
 * (D-dev4-01). Rotation issues a new secret and keeps the old one valid for {@code yhrm.saas.api.rotation-grace}
 * (D-dev4-02); revocation is immediate and ends every access token. Every change is row-audited
 * ({@code audit.audit_event}); usage is counted per client and day.
 *
 * <p>Credentials: an API key is presented as {@code <clientId>.<secret>}; a client-credentials client exchanges
 * {@code client_id} + {@code client_secret} at {@code POST /api/public/oauth/token} for an opaque bearer token valid
 * {@code yhrm.saas.api.token-ttl}. Both resolve to an {@link ApiCaller}.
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

    public ApiClientService(ApiClientStore store, BusinessClock clock,
            @Qualifier(SaasDb.TX) PlatformTransactionManager tm,
            @Value("${yhrm.saas.api.token-ttl:15m}") Duration tokenTtl,
            @Value("${yhrm.saas.api.rotation-grace:24h}") Duration rotationGrace) {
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
        return get(id);
    }

    /** A new secret; the previous one stays valid for the grace window unless {@code immediate}. */
    @SaasTransactional
    public Issued rotate(UUID id, boolean immediate) {
        Client c = active(id);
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
        store.revoke(id, reason.strip(), TenantContext.current().userAccountId());
        return get(id);
    }

    // ---------------------------------------------------------------- authentication (public API)

    /** An API key {@code <clientId>.<secret>}; empty when unknown, wrong, expired or revoked. */
    public Optional<ApiCaller> authenticateKey(String presented) {
        int dot = presented == null ? -1 : presented.indexOf('.');
        if (dot <= 0 || !presented.startsWith("yhk_")) {
            return Optional.empty();
        }
        return verify(presented.substring(0, dot), presented.substring(dot + 1), KIND_API_KEY);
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
