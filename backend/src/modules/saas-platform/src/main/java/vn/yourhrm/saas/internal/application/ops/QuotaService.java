package vn.yourhrm.saas.internal.application.ops;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.saas.internal.application.cache.CacheInvalidation;
import vn.yourhrm.saas.internal.application.cache.CacheInvalidationBus;
import vn.yourhrm.saas.internal.application.audit.PlatformAudit;
import vn.yourhrm.saas.internal.infra.PlatformTransactional;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.saas.internal.infra.ops.QuotaStore;
import vn.yourhrm.saas.internal.infra.ops.QuotaStore.QuotaRow;
import vn.yourhrm.saas.internal.infra.ops.ToggleStore;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.PlatformContext;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Per-tenant quotas in the back-office (US-SAAS-075, NFR-SAAS-005): concurrent jobs, report runs and export files per
 * hour, e-mails per minute. Without an operator value a quota defaults to {@code default-share} (20 %) of the shared
 * pool capacity ({@code yhrm.saas.quotas.pool.*}), at least 1; an operator sets or resets a tenant's value without a
 * deploy, with a reason, audited (row audit + platform audit chain). The values are read through
 * {@code TenantLimits.limit("quota.*")}; enforcement in the job queue fair share is TECH (the e-mail worker applies
 * {@code quota.emails_per_minute}).
 */
@Service
@EnableConfigurationProperties(QuotaService.PoolCapacity.class)
public class QuotaService {

    @ConfigurationProperties(prefix = "yhrm.saas.quotas")
    public record PoolCapacity(Map<String, Integer> pool, java.math.BigDecimal defaultShare) {

        public PoolCapacity {
            Map<String, Integer> p = new LinkedHashMap<>();
            p.put("quota.concurrent_jobs", 10);
            p.put("quota.report_runs_per_hour", 500);
            p.put("quota.export_files_per_hour", 200);
            p.put("quota.emails_per_minute", 300);
            p.put("quota.api_requests_per_minute", 3000);   // public API, BR-SAAS-057 (20 % = 600 per tenant)
            if (pool != null) {
                pool.forEach((k, v) -> p.put(k.startsWith("quota.") ? k : "quota." + k, v));
            }
            pool = Map.copyOf(p);
            defaultShare = defaultShare == null ? new java.math.BigDecimal("0.20") : defaultShare;
        }
    }

    /** One quota of a tenant; {@code source} OPERATOR or DEFAULT. */
    public record QuotaView(String key, int limit, int defaultLimit, int poolCapacity, String source, String reason,
            Instant updatedAt, UUID updatedBy) {
    }

    private final PoolCapacity capacity;
    private final QuotaStore store;
    private final ToggleStore tenants;
    private final PlatformAudit audit;
    private final ObjectProvider<CacheInvalidationBus> bus;
    private final TransactionTemplate readTx;
    private final Cache<UUID, Map<String, Integer>> cache;

    public QuotaService(PoolCapacity capacity, QuotaStore store, ToggleStore tenants, PlatformAudit audit,
            ObjectProvider<CacheInvalidationBus> bus, @Qualifier(SaasDb.TX) PlatformTransactionManager tx,
            @Value("${yhrm.saas.quotas.ttl:30s}") Duration ttl) {
        this.capacity = capacity;
        this.store = store;
        this.tenants = tenants;
        this.audit = audit;
        this.bus = bus;
        this.readTx = new TransactionTemplate(tx);
        this.readTx.setReadOnly(true);
        this.cache = Caffeine.newBuilder().maximumSize(10_000).expireAfterWrite(ttl).build();
    }

    /** The quota {@code key} of the bound tenant; empty for an unknown key. */
    public OptionalLong limit(String key) {
        if (!capacity.pool().containsKey(key)) {
            return OptionalLong.empty();
        }
        Map<String, Integer> own = TenantContext.optional().isEmpty() ? Map.of()
                : cache.get(TenantContext.current().tenantId(), t -> readTx.execute(st -> store.mine().stream()
                        .collect(Collectors.toMap(QuotaRow::key, QuotaRow::limit))));
        Integer v = own.get(key);
        return OptionalLong.of(v != null ? v : defaultLimit(key));
    }

    int defaultLimit(String key) {
        return Math.max(1, java.math.BigDecimal.valueOf(capacity.pool().get(key)).multiply(capacity.defaultShare())
                .setScale(0, java.math.RoundingMode.FLOOR).intValueExact());
    }

    @PlatformTransactional(readOnly = true)
    public List<QuotaView> ofTenant(UUID tenantId) {
        requireTenant(tenantId);
        Map<String, QuotaRow> rows = store.of(tenantId).stream()
                .collect(Collectors.toMap(QuotaRow::key, r -> r));
        List<QuotaView> out = new ArrayList<>();
        capacity.pool().keySet().stream().sorted().forEach(k -> {
            QuotaRow r = rows.get(k);
            out.add(new QuotaView(k, r == null ? defaultLimit(k) : r.limit(), defaultLimit(k), capacity.pool().get(k),
                    r == null ? "DEFAULT" : "OPERATOR", r == null ? null : r.reason(),
                    r == null ? null : r.updatedAt(), r == null ? null : r.updatedBy()));
        });
        return out;
    }

    /** Sets the tenant's quota ({@code limit} null = back to the default). */
    @PlatformTransactional
    public List<QuotaView> set(UUID tenantId, String key, Integer limit, String reason) {
        requireTenant(tenantId);
        if (!capacity.pool().containsKey(key)) {
            throw ApiException.notFound("quota", key);
        }
        if (reason == null || reason.isBlank()) {
            throw ApiException.unprocessable("reason-required", "A reason is required to change a tenant's quota");
        }
        if (limit != null && (limit < 0 || limit > capacity.pool().get(key))) {
            throw ApiException.unprocessable("invalid-limit",
                    key + " is 0.." + capacity.pool().get(key) + " (the pool capacity)");
        }
        Integer before = store.find(tenantId, key).map(QuotaRow::limit).orElse(null);
        if (limit == null) {
            store.reset(tenantId, key);
        } else {
            store.set(tenantId, key, limit, reason.strip(), PlatformContext.operatorId());
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("key", key);
        detail.put("from", before == null ? "DEFAULT" : before);
        detail.put("to", limit == null ? "DEFAULT" : limit);
        detail.put("reason", reason.strip());
        audit.append(tenantId, "tenant.QuotaChanged", detail);
        afterCommit(() -> bus.ifAvailable(b -> b.broadcast(
                new CacheInvalidation(CacheInvalidation.Kind.QUOTAS, tenantId))));
        return ofTenant(tenantId);
    }

    public void evict(UUID tenantId) {
        cache.invalidate(tenantId);
    }

    public void evictAll() {
        cache.invalidateAll();
    }

    private void requireTenant(UUID tenantId) {
        if (!tenants.tenantExists(tenantId)) {
            throw ApiException.notFound("tenant", tenantId);
        }
    }

    static void afterCommit(Runnable r) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    r.run();
                }
            });
        } else {
            r.run();
        }
    }
}
