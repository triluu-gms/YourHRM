package vn.yourhrm.saas.internal.application.legal;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.saas.internal.domain.legal.DatedValue;
import vn.yourhrm.saas.internal.domain.legal.LegalPack;
import vn.yourhrm.saas.internal.domain.legal.OverrideBounds;
import vn.yourhrm.saas.internal.domain.legal.OverrideSet;
import vn.yourhrm.saas.internal.domain.legal.ParamDefinition;
import vn.yourhrm.saas.internal.domain.legal.ParamOverride;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.saas.internal.infra.legal.LegalPackStore;
import vn.yourhrm.saas.internal.infra.legal.OverrideStore;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Resolution of legal parameters (ADR-0010 §3, DESIGN §6): the value of a key on a date from the current published
 * pack, replaced by the tenant's ACTIVE override at the most specific matching scope (TENANT → LEGAL_ENTITY →
 * LOCATION). A FLOOR / CAP override never undercuts the statute: if a later pack moved the statutory value past it,
 * the statutory value is used until the tenant activates a new set.
 *
 * <p>Caching (Caffeine, per instance): pack content is immutable once published, so values, MAP rows and override
 * lines of a set are cached without expiry (size-bounded). Only the pointers move: the current pack and the tenant's
 * ACTIVE set are re-read after {@code yhrm.saas.lps.pointer-ttl} (default 30 s), and at once on every instance when a
 * pack is published or a set activated ({@code CacheInvalidationBus}: Valkey pub/sub, or this instance only).
 * A cache miss reads in a read-only SaaS transaction of its own.
 */
@Component
public class LegalParameterResolver {

    /** A resolved value with its provenance. */
    public record Resolved(Object value, LegalPack pack, ParamOverride override, DatedValue statutory) {

        public boolean overridden() {
            return override != null;
        }
    }

    private record ValuesKey(UUID packId, String key) {
    }

    private record RowKey(UUID valueId, String rowKey) {
    }

    private record ActiveSet(Optional<OverrideSet> set) {
    }

    private final LegalPackStore packs;
    private final OverrideStore overrides;
    private final TransactionTemplate readTx;

    private final Cache<String, Optional<LegalPack>> currentPack;
    private final Cache<Long, Optional<LegalPack>> packByVersion;
    private final Cache<String, Map<String, ParamDefinition>> definitions;
    private final Cache<ValuesKey, List<DatedValue>> values;
    private final Cache<RowKey, Optional<Object>> mapRows;
    private final Cache<UUID, ActiveSet> activeSets;
    private final Cache<UUID, List<ParamOverride>> setLines;

    public LegalParameterResolver(LegalPackStore packs, OverrideStore overrides,
            @Qualifier(SaasDb.TX) PlatformTransactionManager tx,
            @Value("${yhrm.saas.lps.pointer-ttl:30s}") Duration pointerTtl) {
        this.packs = packs;
        this.overrides = overrides;
        this.readTx = new TransactionTemplate(tx);
        this.readTx.setReadOnly(true);
        this.currentPack = Caffeine.newBuilder().expireAfterWrite(pointerTtl).build();
        this.packByVersion = Caffeine.newBuilder().maximumSize(64).expireAfterWrite(pointerTtl).build();
        this.definitions = Caffeine.newBuilder().expireAfterWrite(pointerTtl).build();
        this.values = Caffeine.newBuilder().maximumSize(20_000).build();
        this.mapRows = Caffeine.newBuilder().maximumSize(100_000).build();
        this.activeSets = Caffeine.newBuilder().maximumSize(10_000).expireAfterWrite(pointerTtl).build();
        this.setLines = Caffeine.newBuilder().maximumSize(10_000).build();
    }

    // ---------------------------------------------------------------- packs and definitions

    public Optional<LegalPack> currentPack() {
        return currentPack.get(LegalPack.VN, c -> read(() -> packs.currentPack(c)));
    }

    public Optional<LegalPack> publishedPack(long version) {
        return packByVersion.get(version, v -> read(() -> packs.publishedPack(LegalPack.VN, v)));
    }

    public Map<String, ParamDefinition> definitions() {
        return definitions.get("all", k -> read(packs::definitions));
    }

    public Optional<ParamDefinition> definition(String key) {
        return Optional.ofNullable(definitions().get(key));
    }

    /** The effective history of {@code key} in {@code pack}, oldest first. */
    public List<DatedValue> history(LegalPack pack, String key) {
        return values.get(new ValuesKey(pack.id(), key), k -> read(() -> packs.values(k.packId(), k.key())));
    }

    public Optional<DatedValue> statutory(LegalPack pack, String key, LocalDate asOf) {
        return history(pack, key).stream().filter(v -> v.covers(asOf)).findFirst();
    }

    public List<String> keysOn(LegalPack pack, LocalDate asOf) {
        return read(() -> packs.keysOn(pack.id(), asOf));
    }

    // ---------------------------------------------------------------- overrides

    /** The tenant's ACTIVE override set; empty without a tenant context. */
    public Optional<OverrideSet> activeSet() {
        Optional<TenantContext> ctx = TenantContext.optional();
        if (ctx.isEmpty()) {
            return Optional.empty();
        }
        return activeSets.get(ctx.get().tenantId(), t -> new ActiveSet(read(overrides::activeSet))).set();
    }

    public List<ParamOverride> lines(OverrideSet set) {
        return setLines.get(set.id(), id -> read(() -> overrides.lines(id)));
    }

    /** Forget the current-pack pointer and the key catalogue (after a publication on this instance). */
    public void evictPacks() {
        currentPack.invalidateAll();
        definitions.invalidateAll();
    }

    /** Forget every pointer and catalogue (after a cache-bus reconnect); immutable content stays cached. */
    public void evictAll() {
        evictPacks();
        packByVersion.invalidateAll();
        activeSets.invalidateAll();
    }

    /** Forget the tenant's ACTIVE set pointer (after an activation on this instance). */
    public void evictActiveSet(UUID tenantId) {
        activeSets.invalidate(tenantId);
    }

    /** The most specific ACTIVE override of {@code key} on {@code asOf} for the scope; empty when none applies. */
    public Optional<ParamOverride> override(String key, UUID legalEntityId, UUID locationId, LocalDate asOf) {
        return activeSet().flatMap(set -> lines(set).stream()
                .filter(o -> o.key().equals(key) && o.covers(asOf) && o.appliesTo(legalEntityId, locationId))
                .max(Comparator.comparing(ParamOverride::level)));
    }

    // ---------------------------------------------------------------- resolution

    /** {@code getParam(key, scope, asOf)} against {@code pack}. Empty when neither the pack nor an override has it. */
    public Optional<Resolved> resolve(LegalPack pack, String key, UUID legalEntityId, UUID locationId,
            LocalDate asOf) {
        Optional<ParamDefinition> def = definition(key);
        if (def.isEmpty()) {
            return Optional.empty();
        }
        DatedValue statutory = statutory(pack, key, asOf).orElse(null);
        Optional<ParamOverride> ov = def.get().overridable()
                ? override(key, legalEntityId, locationId, asOf) : Optional.empty();
        if (ov.isPresent()) {
            Object value = statutory == null ? ov.get().value()
                    : OverrideBounds.clamp(def.get().overrideRule(), ov.get().value(), statutory.value());
            return Optional.of(new Resolved(value, pack, ov.get(), statutory));
        }
        return statutory == null ? Optional.empty()
                : Optional.of(new Resolved(statutory.value(), pack, null, statutory));
    }

    /**
     * Row {@code rowKey} of MAP {@code key}. The pack holds the map in {@code legal_param_table_row} (large maps) or
     * inline as a JSON object in {@code value_json}. A MAP override's value is either the row value itself (the
     * scope's own row, e.g. the region of one location) or {@code {"rows": {rowKey: rowValue, ...}}} for selected rows.
     */
    public Optional<Resolved> resolveRow(LegalPack pack, String key, String rowKey, UUID legalEntityId,
            UUID locationId, LocalDate asOf) {
        Optional<ParamDefinition> def = definition(key);
        if (def.isEmpty() || rowKey == null) {
            return Optional.empty();
        }
        DatedValue statutory = statutory(pack, key, asOf).orElse(null);
        Optional<ParamOverride> ov = def.get().overridable()
                ? override(key, legalEntityId, locationId, asOf) : Optional.empty();
        if (ov.isPresent()) {
            Optional<Object> row = overrideRow(ov.get().value(), rowKey);
            if (row.isPresent()) {
                return Optional.of(new Resolved(row.get(), pack, ov.get(), statutory));
            }
        }
        if (statutory == null) {
            return Optional.empty();
        }
        Optional<Object> row = statutory.value() instanceof Map<?, ?> inline && !inline.isEmpty()
                ? Optional.ofNullable(inline.get(rowKey))
                : mapRows.get(new RowKey(statutory.id(), rowKey), k -> read(() -> packs.mapRow(k.valueId(), k.rowKey())));
        return row.map(r -> new Resolved(r, pack, null, statutory));
    }

    private static Optional<Object> overrideRow(Object value, String rowKey) {
        if (value instanceof Map<?, ?> m && m.get("rows") instanceof Map<?, ?> rows) {
            return Optional.ofNullable(rows.get(rowKey));
        }
        return Optional.ofNullable(value);
    }

    private <T> T read(Supplier<T> op) {
        return readTx.execute(s -> op.get());
    }
}
