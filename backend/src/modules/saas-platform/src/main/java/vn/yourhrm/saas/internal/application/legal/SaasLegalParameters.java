package vn.yourhrm.saas.internal.application.legal;

import java.time.LocalDate;
import java.util.Map;
import java.util.Optional;
import java.util.SortedSet;
import java.util.TreeSet;
import vn.yourhrm.saas.internal.domain.legal.LegalPack;
import vn.yourhrm.shared.common.legal.LegalParameters;

/**
 * The Legal Parameter Service other modules call ({@link LegalParameters}, PR-06): reads the published packs and the
 * tenant's ACTIVE overrides through {@link LegalParameterResolver}. Registered by {@link LegalParametersConfiguration}
 * unless {@code yhrm.saas.lps.enabled=false} (local dev and tests keep their stand-ins).
 */
public class SaasLegalParameters implements LegalParameters {

    private final LegalParameterResolver resolver;

    public SaasLegalParameters(LegalParameterResolver resolver) {
        this.resolver = resolver;
    }

    @Override
    public Optional<Value> value(String key, Scope scope, LocalDate asOf) {
        return resolver.currentPack().flatMap(pack -> resolver.resolve(pack, key, scope.legalEntityId(),
                        scope.locationId(), asOf))
                .map(r -> new Value(r.value(), r.pack().id(), r.pack().version(), r.overridden()));
    }

    @Override
    public Optional<MapEntry> mapEntry(String key, String rowKey, Scope scope, LocalDate asOf) {
        return resolver.currentPack().flatMap(pack -> row(pack, key, rowKey, scope, asOf));
    }

    @Override
    public Optional<MapEntry> mapEntry(String key, String rowKey, Scope scope, LocalDate asOf, long packVersion) {
        return resolver.publishedPack(packVersion).flatMap(pack -> row(pack, key, rowKey, scope, asOf));
    }

    @Override
    public SortedSet<String> keys(Scope scope, LocalDate asOf) {
        SortedSet<String> keys = new TreeSet<>();
        resolver.currentPack().ifPresent(pack -> keys.addAll(resolver.keysOn(pack, asOf)));
        resolver.activeSet().ifPresent(set -> resolver.lines(set).stream()
                .filter(o -> o.covers(asOf) && o.appliesTo(scope.legalEntityId(), scope.locationId()))
                .forEach(o -> keys.add(o.key())));
        return keys;
    }

    @SuppressWarnings("unchecked")
    private Optional<MapEntry> row(LegalPack pack, String key, String rowKey, Scope scope, LocalDate asOf) {
        return resolver.resolveRow(pack, key, rowKey, scope.legalEntityId(), scope.locationId(), asOf)
                .map(r -> new MapEntry(r.value() instanceof Map<?, ?> m ? (Map<String, Object>) m
                        : Map.of("value", r.value()), pack.version(), r.overridden()));
    }
}
