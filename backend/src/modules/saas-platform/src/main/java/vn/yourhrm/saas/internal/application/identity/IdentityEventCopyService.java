package vn.yourhrm.saas.internal.application.identity;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.saas.internal.domain.identity.IdentityProvider;
import vn.yourhrm.saas.internal.domain.identity.IdentityProvider.SecurityEvent;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.saas.internal.infra.identity.IdentityEventCursorStore;
import vn.yourhrm.saas.internal.infra.identity.IdentityEventCursorStore.Cursor;
import vn.yourhrm.shared.auth.api.spi.TenantUserDirectory;
import vn.yourhrm.shared.auth.api.spi.TenantUserDirectory.DirectoryUser;
import vn.yourhrm.shared.common.audit.IdentitySecurityEvents;
import vn.yourhrm.shared.common.audit.IdentitySecurityEvents.IdentityEvent;
import vn.yourhrm.shared.common.tenancy.PlatformContext;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Copies the identity provider's security events of every tenant (sign-in, failed sign-in, lockout, logout, password
 * and MFA changes, revoked sessions; US-SAAS-029) into the tenant audit store through Core's
 * {@link IdentitySecurityEvents} (BR-CORE-091, BR-SAAS-085), so they are part of the tamper-evident trail and found by
 * the audit search, beyond the provider's own event retention. The security report keeps reading the provider live.
 *
 * <p>Per tenant, under an advisory lock (one instance at a time): the events since the cursor are read oldest first
 * and appended one by one (Core writes each in its own transaction); the cursor ({@code saas.identity_event_cursor})
 * remembers the time of the last copied event and the keys of the events at exactly that time, so a pass never copies
 * an event twice unless it fails between Core's write and the cursor update (at-least-once). A full page from the
 * provider narrows the window (the provider answers newest first). Without a cursor a tenant starts
 * {@code initial-lookback} ago. Events older than {@code lag} with no newer event move the cursor forward.
 */
@Service
public class IdentityEventCopyService {

    private static final Logger log = LoggerFactory.getLogger(IdentityEventCopyService.class);
    private static final int MAX_NARROWING = 12;

    /** One tenant's pass. */
    public record Result(UUID tenantId, int read, int copied, Instant cursor, String error) {
    }

    private final IdentityProvider idp;
    private final TenantUserDirectory directory;
    private final ObjectProvider<IdentitySecurityEvents> sink;
    private final IdentityEventCursorStore store;
    private final BusinessClock clock;
    private final TransactionTemplate saasTx;
    private final TransactionTemplate platformTx;
    private final Duration initialLookback;
    private final Duration lag;
    private final int batch;

    IdentityEventCopyService(IdentityProvider idp, TenantUserDirectory directory,
            ObjectProvider<IdentitySecurityEvents> sink, IdentityEventCursorStore store, BusinessClock clock,
            @Qualifier(SaasDb.TX) PlatformTransactionManager saasTm,
            @Qualifier(PlatformDb.TX) PlatformTransactionManager platformTm,
            @Value("${yhrm.saas.identity.event-copy.initial-lookback:P1D}") Duration initialLookback,
            @Value("${yhrm.saas.identity.event-copy.lag:PT2M}") Duration lag,
            @Value("${yhrm.saas.identity.event-copy.batch:2000}") int batch) {
        this.idp = idp;
        this.directory = directory;
        this.sink = sink;
        this.store = store;
        this.clock = clock;
        this.saasTx = new TransactionTemplate(saasTm);
        this.platformTx = new TransactionTemplate(platformTm);
        this.platformTx.setReadOnly(true);
        this.initialLookback = initialLookback;
        this.lag = lag;
        this.batch = batch;
    }

    /** One pass over every live tenant; a failing tenant is logged and retried on the next pass. */
    public List<Result> copyAll() {
        if (sink.getIfAvailable() == null) {
            return List.of();
        }
        List<UUID> tenants = call(() -> PlatformContext.call("IDENTITY_EVENT_COPY",
                () -> platformTx.execute(s -> store.tenants())));
        List<Result> out = new ArrayList<>();
        for (UUID t : tenants) {
            try {
                out.add(copy(t));
            } catch (RuntimeException e) {
                log.warn("Copying the identity events of tenant {} failed: {}", t, e.toString());
            }
        }
        return out;
    }

    /** One tenant's pass; null result fields when another instance holds the tenant's lock. */
    public Result copy(UUID tenant) {
        IdentitySecurityEvents target = sink.getIfAvailable();
        if (target == null) {
            return new Result(tenant, 0, 0, null, "no-audit-store");
        }
        return call(() -> TenantContext.callWith(new TenantContext(tenant, null, null, null, null),
                () -> saasTx.execute(s -> {
                    if (!store.tryLock(tenant)) {
                        return new Result(tenant, 0, 0, null, "locked");
                    }
                    return pass(tenant, target, store.find(tenant).orElse(null));
                })));
    }

    private Result pass(UUID tenant, IdentitySecurityEvents target, Cursor cursor) {
        Instant now = clock.now();
        Instant from = cursor != null && cursor.lastEventAt() != null ? cursor.lastEventAt()
                : now.minus(initialLookback).truncatedTo(ChronoUnit.MILLIS);
        if (!from.isBefore(now)) {
            return new Result(tenant, 0, 0, from, null);
        }
        List<SecurityEvent> events;
        Instant end = now;
        try {
            events = idp.securityEvents(tenant, from, end, batch);
            for (int i = 0; events.size() >= batch && i < MAX_NARROWING; i++) {
                Instant mid = from.plus(Duration.between(from, end).dividedBy(2));
                if (!mid.isAfter(from)) {
                    break;
                }
                end = mid;
                events = idp.securityEvents(tenant, from, end, batch);
            }
        } catch (RuntimeException e) {
            log.warn("Reading the identity events of tenant {} failed: {}", tenant, e.toString());
            store.save(tenant, cursor == null ? null : cursor.lastEventAt(),
                    cursor == null ? List.of() : cursor.lastKeys(), 0, "identity-provider-unavailable");
            return new Result(tenant, 0, 0, cursor == null ? null : cursor.lastEventAt(),
                    "identity-provider-unavailable");
        }
        if (events.size() >= batch) {
            log.warn("Tenant {} has more than {} identity events in {}..{}; the oldest of them are not copied",
                    tenant, batch, from, end);
        }
        List<SecurityEvent> ordered = new ArrayList<>(events);
        ordered.sort(Comparator.comparing(SecurityEvent::at));
        Map<UUID, UUID> users = ordered.isEmpty() ? Map.of() : userAccounts(tenant);
        Set<String> skip = cursor == null ? Set.of() : Set.copyOf(cursor.lastKeys());

        Instant lastAt = cursor == null ? null : cursor.lastEventAt();
        Set<String> lastKeys = new LinkedHashSet<>(cursor == null ? List.of() : cursor.lastKeys());
        int copied = 0;
        String error = null;
        for (SecurityEvent e : ordered) {
            String key = key(e);
            // the provider (Keycloak) and the cursor column keep milliseconds at most
            Instant at = e.at().truncatedTo(ChronoUnit.MILLIS);
            if (cursor != null && at.equals(cursor.lastEventAt()) && skip.contains(key)) {
                continue;
            }
            try {
                target.append(tenant, new IdentityEvent(e.at(), e.type(), e.identityId(),
                        e.identityId() == null ? null : users.get(e.identityId()), e.error(), e.ipAddress(), key));
            } catch (RuntimeException ex) {
                log.warn("Appending an identity event of tenant {} to the audit failed: {}", tenant, ex.toString());
                error = "audit-append-failed";
                break;
            }
            copied++;
            if (!at.equals(lastAt)) {
                lastAt = at;
                lastKeys.clear();
            }
            lastKeys.add(key);
        }
        if (error == null) {
            // nothing newer can still appear before end - lag: move the cursor there
            Instant settled = end.minus(lag).truncatedTo(ChronoUnit.MILLIS);
            if (lastAt == null || settled.isAfter(lastAt)) {
                lastAt = settled.isAfter(from) ? settled : from;
                lastKeys.clear();
            }
        }
        store.save(tenant, lastAt, List.copyOf(lastKeys), copied, error);
        return new Result(tenant, ordered.size(), copied, lastAt, error);
    }

    private Map<UUID, UUID> userAccounts(UUID tenant) {
        Map<UUID, UUID> out = new HashMap<>();
        for (DirectoryUser u : directory.withIdentity(tenant)) {
            if (u.identityId() != null) {
                out.put(u.identityId(), u.userAccountId());
            }
        }
        return out;
    }

    /** Stable key of a provider event (its fields have no id of their own): sha-256 prefix. */
    static String key(SecurityEvent e) {
        String raw = e.at().toEpochMilli() + "|" + e.type() + "|" + e.identityId() + "|" + e.error() + "|"
                + e.ipAddress();
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(h, 0, 12);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static <T> T call(Callable<T> op) {
        try {
            return op.call();
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
