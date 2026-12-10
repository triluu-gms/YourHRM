package vn.yourhrm.saas.internal.application.legal;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.saas.internal.domain.legal.DatedValue;
import vn.yourhrm.saas.internal.domain.legal.LegalPack;
import vn.yourhrm.saas.internal.domain.legal.OverrideBounds;
import vn.yourhrm.saas.internal.domain.legal.OverrideSet;
import vn.yourhrm.saas.internal.domain.legal.ParamDefinition;
import vn.yourhrm.saas.internal.domain.legal.ParamOverride;
import vn.yourhrm.saas.internal.infra.SaasTransactional;
import vn.yourhrm.saas.internal.infra.legal.LegalPackStore;
import vn.yourhrm.saas.internal.infra.legal.OverrideStore;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Which parameter values a result used (US-SAAS-037, NFR-SAAS-017): from the {@code packVersion} and
 * {@code overrideVersion} stamped on a payroll / attendance result, the values of that pack (published packs are
 * immutable) and of that override set (lines never change) on the result's date and scope, resolved as LPS resolved
 * them then (most specific override, FLOOR / CAP never undercut the statute); exportable for audit. Also the history of
 * one key across every published pack and the tenant's override sets (US-SAAS-035 "history of changes").
 */
@Service
public class LegalProvenanceService {

    /** @param source PACK, OVERRIDE or NONE */
    public record UsedValue(String key, String valueType, String unit, String source, Object value,
            Object statutoryValue, LocalDate statutoryFrom, LocalDate statutoryTo, String legalRef,
            String overrideLevel, UUID overrideId, String justification) {
    }

    public record Provenance(long packVersion, UUID packId, String packTitle, Instant packPublishedAt,
            Integer overrideVersion, String overrideStatus, LocalDate asOf, UUID legalEntityId, UUID locationId,
            List<UsedValue> values) {
    }

    public record PackValues(long packVersion, String status, Instant publishedAt, List<DatedValue> values) {
    }

    public record OverrideLines(int overrideVersion, String status, Instant activatedAt, List<ParamOverride> lines) {
    }

    public record KeyHistory(String key, ParamDefinition definition, List<PackValues> packs,
            List<OverrideLines> overrides) {
    }

    private final LegalParameterResolver resolver;
    private final LegalPackStore packs;
    private final OverrideStore overrides;

    public LegalProvenanceService(LegalParameterResolver resolver, LegalPackStore packs, OverrideStore overrides) {
        this.resolver = resolver;
        this.packs = packs;
        this.overrides = overrides;
    }

    @SaasTransactional(readOnly = true)
    public Provenance provenance(long packVersion, Integer overrideVersion, LocalDate asOf, UUID legalEntityId,
            UUID locationId, Collection<String> keys) {
        if (asOf == null) {
            throw ApiException.unprocessable("as-of-required", "asOf (the result's date) is required");
        }
        if (locationId != null && legalEntityId == null) {
            throw ApiException.unprocessable("legal-entity-required",
                    "A location scope needs the legal entity the location belongs to");
        }
        LegalPack pack = resolver.publishedPack(packVersion)
                .orElseThrow(() -> ApiException.notFound("published legal pack", packVersion));
        OverrideSet set = null;
        List<ParamOverride> lines = List.of();
        if (overrideVersion != null && overrideVersion > 0) {
            set = overrides.findByVersion(overrideVersion)
                    .filter(s -> s.activatedAt() != null)
                    .orElseThrow(() -> ApiException.notFound("activated override set", overrideVersion));
            lines = resolver.lines(set);
        }
        Map<String, ParamDefinition> defs = resolver.definitions();
        List<String> wanted = keys == null || keys.isEmpty()
                ? new ArrayList<>(packs.keysOn(pack.id(), asOf)) : List.copyOf(keys);
        if (keys == null || keys.isEmpty()) {
            for (ParamOverride o : lines) {
                if (!wanted.contains(o.key())) {
                    wanted.add(o.key());
                }
            }
            wanted.sort(null);
        }
        List<UsedValue> out = new ArrayList<>();
        for (String key : wanted) {
            ParamDefinition d = defs.get(key);
            DatedValue st = resolver.statutory(pack, key, asOf).orElse(null);
            Optional<ParamOverride> ov = d == null || !d.overridable() ? Optional.empty() : lines.stream()
                    .filter(o -> o.key().equals(key) && o.covers(asOf) && o.appliesTo(legalEntityId, locationId))
                    .max(Comparator.comparing(ParamOverride::level));
            Object value = null;
            String source = "NONE";
            if (ov.isPresent()) {
                value = st == null ? ov.get().value()
                        : OverrideBounds.clamp(d.overrideRule(), ov.get().value(), st.value());
                source = "OVERRIDE";
            } else if (st != null) {
                value = st.value();
                source = "PACK";
            }
            out.add(new UsedValue(key, d == null ? null : d.valueType(), d == null ? null : d.unit(), source, value,
                    st == null ? null : st.value(), st == null ? null : st.validFrom(),
                    st == null ? null : st.validTo(), st == null ? null : st.legalRef(),
                    ov.map(o -> o.level().name()).orElse(null), ov.map(ParamOverride::id).orElse(null),
                    ov.map(ParamOverride::justification).orElse(null)));
        }
        return new Provenance(pack.version(), pack.id(), pack.title(), pack.publishedAt(),
                set == null ? null : set.version(), set == null ? null : set.status(), asOf, legalEntityId,
                locationId, out);
    }

    @SaasTransactional(readOnly = true)
    public KeyHistory history(String key) {
        ParamDefinition d = resolver.definition(key).orElseThrow(() -> ApiException.notFound("legal parameter", key));
        List<PackValues> packValues = packs.publishedPacks(LegalPack.VN).stream()
                .map(p -> new PackValues(p.version(), p.status(), p.publishedAt(), resolver.history(p, key)))
                .toList();
        List<OverrideLines> sets = overrides.sets().stream()
                .filter(s -> s.activatedAt() != null)
                .map(s -> new OverrideLines(s.version(), s.status(), s.activatedAt(),
                        resolver.lines(s).stream().filter(o -> o.key().equals(key)).toList()))
                .filter(o -> !o.lines().isEmpty())
                .toList();
        return new KeyHistory(key, d, packValues, sets);
    }

    /** The provenance as CSV for the audit file (UTF-8, comma-separated, values as JSON where structured). */
    public static String csv(Provenance p) {
        StringBuilder b = new StringBuilder();
        b.append("pack_version,override_version,as_of,legal_entity_id,location_id,key,source,value,statutory_value,")
                .append("statutory_from,statutory_to,legal_ref,override_level,justification\n");
        for (UsedValue v : p.values()) {
            b.append(String.join(",", List.of(String.valueOf(p.packVersion()), str(p.overrideVersion()),
                    p.asOf().toString(), str(p.legalEntityId()), str(p.locationId()), cell(v.key()), v.source(),
                    cell(Json.write(v.value())), cell(Json.write(v.statutoryValue())), str(v.statutoryFrom()),
                    str(v.statutoryTo()), cell(v.legalRef()), str(v.overrideLevel()), cell(v.justification()))))
                    .append('\n');
        }
        return b.toString();
    }

    private static String str(Object o) {
        return o == null ? "" : o.toString();
    }

    private static String cell(String s) {
        if (s == null) {
            return "";
        }
        String v = s;
        if (!v.isEmpty() && ("=+@".indexOf(v.charAt(0)) >= 0
                || (v.charAt(0) == '-' && (v.length() == 1 || !Character.isDigit(v.charAt(1)))))) {
            v = "'" + v;      // no formula injection in spreadsheet tools
        }
        return v.contains(",") || v.contains("\"") || v.contains("\n") ? "\"" + v.replace("\"", "\"\"") + "\"" : v;
    }
}
