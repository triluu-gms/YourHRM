package vn.yourhrm.saas.internal.infra.identity;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import vn.yourhrm.saas.internal.domain.identity.IdentityPolicy;
import vn.yourhrm.saas.internal.domain.identity.IdentityProvider;

/**
 * In-memory identity provider for tests ({@code yhrm.saas.identity.provider=in-memory}). Keeps users, Organization
 * membership, sessions, the pushed policies, the activation e-mails sent and security events, so tests can assert
 * what SaaS asked Keycloak to do. Thread-safe; state is shared by the cached test context, so tests key on their own
 * tenants and identities. Identities Core knows but this fake never created (test fixtures) are created on first use.
 */
public class InMemoryIdentityProvider implements IdentityProvider {

    /** One identity as the fake keeps it. */
    public static final class User {
        public final UUID id;
        public volatile UUID tenantId;
        public volatile String username;
        public volatile String email;
        public volatile boolean enabled = true;
        public volatile boolean emailVerified;
        public volatile boolean hasPassword = true;
        public volatile boolean mfaEnrolled;
        public volatile boolean mfaRequired;
        public volatile LoginMode loginMode = LoginMode.PASSWORD;
        public volatile int sessions;
        public volatile int logouts;
        public volatile boolean ssoOnly;

        User(UUID id) {
            this.id = id;
        }
    }

    /** An activation e-mail as Keycloak would send it (the address is kept only in this fake). */
    public record ActivationMail(UUID identityId, String email, Duration lifespan, String locale, Instant at) {
    }

    private final Map<UUID, User> users = new ConcurrentHashMap<>();
    private final Map<String, UUID> byUsername = new ConcurrentHashMap<>();
    private final Map<UUID, IdentityPolicy> policies = new ConcurrentHashMap<>();
    private final List<ActivationMail> mails = java.util.Collections.synchronizedList(new ArrayList<>());
    private final List<Map.Entry<UUID, SecurityEvent>> events = java.util.Collections.synchronizedList(new ArrayList<>());
    private final Set<UUID> failing = ConcurrentHashMap.newKeySet();
    /** tenant -> broker alias -> broker (SSO, BR-SAAS-040/041); the secret is kept only as "set". */
    private final Map<UUID, Map<String, vn.yourhrm.saas.internal.domain.identity.SsoConnection.BrokerDefinition>>
            brokers = new ConcurrentHashMap<>();
    private final Set<String> brokerSecrets = ConcurrentHashMap.newKeySet();
    /** tenant -> identities added as Organization members (BR-SAAS-044 links). */
    private final Map<UUID, Set<UUID>> members = new ConcurrentHashMap<>();

    /** identity -> broker aliases it is linked to (SSO, D-dev3-11). */
    private final Map<UUID, Set<String>> brokerLinks = new ConcurrentHashMap<>();

    /** Links the identity to a broker, as Keycloak's first-broker-login would (tests). */
    public void linkBroker(UUID identityId, String brokerAlias) {
        brokerLinks.computeIfAbsent(identityId, i -> ConcurrentHashMap.newKeySet()).add(brokerAlias);
    }

    public boolean brokerLinked(UUID identityId, String brokerAlias) {
        return brokerLinks.getOrDefault(identityId, Set.of()).contains(brokerAlias);
    }

    @Override
    public void removeBrokerLink(UUID tenantId, UUID identityId, String brokerAlias) {
        brokerLinks.getOrDefault(identityId, Set.of()).remove(brokerAlias);
    }

    /** Whether the identity was added to the tenant's Organization by a link (tests). */
    public boolean linkedMember(UUID tenantId, UUID identityId) {
        return members.getOrDefault(tenantId, Set.of()).contains(identityId);
    }

    @Override
    public void addMember(UUID tenantId, UUID identityId) {
        if (failing.contains(tenantId)) {
            throw new IllegalStateException("identity provider unavailable");
        }
        members.computeIfAbsent(tenantId, t -> ConcurrentHashMap.newKeySet()).add(identityId);
    }

    @Override
    public void removeMember(UUID tenantId, UUID identityId) {
        members.getOrDefault(tenantId, Set.of()).remove(identityId);
    }

    /** The tenant's brokers as Keycloak would hold them (tests). */
    public Map<String, vn.yourhrm.saas.internal.domain.identity.SsoConnection.BrokerDefinition> brokers(UUID tenantId) {
        return Map.copyOf(brokers.getOrDefault(tenantId, Map.of()));
    }

    public boolean brokerHasSecret(UUID tenantId, String alias) {
        return brokerSecrets.contains(tenantId + "/" + alias);
    }

    @Override
    public void upsertBroker(UUID tenantId, vn.yourhrm.saas.internal.domain.identity.SsoConnection.BrokerDefinition b,
            String clientSecret) {
        if (failing.contains(tenantId)) {
            throw new IllegalStateException("identity provider unavailable");
        }
        brokers.computeIfAbsent(tenantId, t -> new ConcurrentHashMap<>()).put(b.alias(), b);
        if (clientSecret != null && !clientSecret.isBlank()) {
            brokerSecrets.add(tenantId + "/" + b.alias());
        }
    }

    @Override
    public void removeBroker(UUID tenantId, String alias) {
        if (failing.contains(tenantId)) {
            throw new IllegalStateException("identity provider unavailable");
        }
        brokers.getOrDefault(tenantId, new ConcurrentHashMap<>()).remove(alias);
        brokerSecrets.remove(tenantId + "/" + alias);
    }

    @Override
    public void setSsoOnly(UUID identityId, boolean ssoOnly) {
        user(identityId).ssoOnly = ssoOnly;
    }

    // ------------------------------------------------------------------ test helpers

    /** The identity, created (enabled, with a password) if the fake has not seen it yet. */
    public User user(UUID identityId) {
        return users.computeIfAbsent(identityId, User::new);
    }

    /** Registers an existing identity as a member of {@code tenantId} (fixtures created by Core only). */
    public User member(UUID tenantId, UUID identityId) {
        User u = user(identityId);
        u.tenantId = tenantId;
        return u;
    }

    public Optional<IdentityPolicy> policy(UUID tenantId) {
        return Optional.ofNullable(policies.get(tenantId));
    }

    public List<ActivationMail> activationMails(UUID identityId) {
        synchronized (mails) {
            return mails.stream().filter(m -> m.identityId().equals(identityId)).toList();
        }
    }

    public List<ActivationMail> activationMailsTo(String email) {
        synchronized (mails) {
            return mails.stream().filter(m -> email.equalsIgnoreCase(m.email())).toList();
        }
    }

    public void record(UUID tenantId, SecurityEvent event) {
        events.add(Map.entry(tenantId, event));
    }

    /** Makes every call about this tenant's policy fail (simulates Keycloak being down). */
    public void failPolicyPush(UUID tenantId, boolean fail) {
        if (fail) {
            failing.add(tenantId);
        } else {
            failing.remove(tenantId);
        }
    }

    // ------------------------------------------------------------------ SPI

    @Override
    public UUID ensureIdentity(UUID tenantId, NewIdentity identity) {
        String key = identity.username().toLowerCase();
        UUID id = byUsername.computeIfAbsent(key, k -> {
            User u = new User(UUID.randomUUID());
            u.tenantId = tenantId;
            u.username = k;
            u.email = identity.email();
            u.hasPassword = false;
            users.put(u.id, u);
            return u.id;
        });
        return id;
    }

    @Override
    public Optional<IdentityState> state(UUID identityId) {
        User u = user(identityId);
        return Optional.of(new IdentityState(u.id, u.enabled, u.emailVerified,
                u.hasPassword, u.mfaEnrolled, u.mfaRequired, u.loginMode, u.sessions));
    }

    @Override
    public void setEnabled(UUID identityId, boolean enabled) {
        User u = user(identityId);
        u.enabled = enabled;
        if (!enabled) {
            u.sessions = 0;
        }
    }

    @Override
    public void switchToEmailOtp(UUID identityId, String personalEmail) {
        User u = user(identityId);
        u.email = personalEmail;
        u.emailVerified = true;
        u.hasPassword = false;
        u.mfaRequired = false;
        u.loginMode = LoginMode.EMAIL_OTP;
        u.enabled = true;
        u.sessions = 0;
        u.logouts++;
    }

    @Override
    public void restorePasswordLogin(UUID identityId, String workEmail) {
        User u = user(identityId);
        u.email = workEmail;
        u.loginMode = LoginMode.PASSWORD;
        u.enabled = true;
    }

    @Override
    public void sendActivation(UUID identityId, Duration lifespan, String locale) {
        User u = user(identityId);
        if (u.email == null) {
            throw new IllegalStateException("Keycloak cannot e-mail an identity without an e-mail address");
        }
        mails.add(new ActivationMail(identityId, u.email, lifespan, locale, Instant.now()));
    }

    @Override
    public void setMfaRequired(UUID identityId, boolean required) {
        user(identityId).mfaRequired = required;
    }

    @Override
    public void resetMfa(UUID identityId) {
        user(identityId).mfaEnrolled = false;
    }

    @Override
    public int logout(UUID identityId) {
        User u = user(identityId);
        int n = u.sessions;
        u.sessions = 0;
        u.logouts++;
        return n;
    }

    @Override
    public List<UserSession> sessions(UUID identityId) {
        User u = user(identityId);
        List<UserSession> out = new ArrayList<>();
        Instant now = Instant.now();
        for (int i = u.sessions; i >= 1; i--) {
            out.add(new UserSession(identityId + "-s" + i, "127.0.0.1", now.minusSeconds(3600L * i), now,
                    List.of("yourhrm-web")));
        }
        return out;
    }

    @Override
    public boolean endSession(UUID identityId, String sessionId) {
        User u = user(identityId);
        boolean mine = sessions(identityId).stream().anyMatch(x -> x.id().equals(sessionId));
        if (mine) {
            u.sessions--;
        }
        return mine;
    }

    @Override
    public int logoutTenant(UUID tenantId) {
        int n = 0;
        for (User u : users.values()) {
            if (tenantId.equals(u.tenantId)) {
                logout(u.id);
                n++;
            }
        }
        return n;
    }

    @Override
    public void applyPolicy(UUID tenantId, IdentityPolicy policy) {
        if (failing.contains(tenantId)) {
            throw new IllegalStateException("identity provider unavailable");
        }
        policies.put(tenantId, policy);
    }

    @Override
    public List<SecurityEvent> securityEvents(UUID tenantId, Instant from, Instant to, int max) {
        synchronized (events) {
            return events.stream().filter(e -> e.getKey().equals(tenantId))
                    .map(Map.Entry::getValue)
                    .filter(e -> !e.at().isBefore(from) && e.at().isBefore(to))
                    .sorted(Comparator.comparing(SecurityEvent::at).reversed())
                    .limit(max).toList();
        }
    }
}
