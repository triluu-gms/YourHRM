package vn.yourhrm.saas.internal.application.legal;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.saas.internal.domain.legal.DatedValue;
import vn.yourhrm.saas.internal.domain.legal.LegalPack;
import vn.yourhrm.saas.internal.domain.legal.ParamDefinition;
import vn.yourhrm.saas.internal.domain.legal.ParamOverride;
import vn.yourhrm.saas.internal.infra.SaasTransactional;
import vn.yourhrm.saas.internal.infra.legal.LegalPackStore;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * What a tenant sees of the Legal Parameter Service: the published packs and, per key, the value in effect on a date
 * for a scope with where it comes from (pack or override), so a result stamped with a pack version can be explained
 * (BR-SAAS-032, US-SAAS-034 last criterion, US-SAAS-037).
 */
@Service
public class LegalParameterViewService {

    public record PackView(UUID id, long version, String title, String status, Object legalReferences,
            Instant publishedAt, boolean current) {
    }

    /**
     * @param source       PACK, OVERRIDE or NONE (the current pack has no value on that date)
     * @param value        the effective value; for a MAP key {@code null} (look rows up by key), see {@code mapRows}
     * @param mapRows      for a MAP key held in rows: their number
     * @param overrideLevel TENANT, LEGAL_ENTITY or LOCATION when an override applies
     */
    public record EffectiveValue(String key, String domainCode, String valueType, String scalarType, String unit,
            String overrideRule, String overrideScope, String descriptionVi, String descriptionEn, String source,
            Object value, Object statutoryValue, LocalDate statutoryFrom, LocalDate statutoryTo, String legalRef,
            Integer mapRows, String overrideLevel, UUID overrideId, String justification) {
    }

    /** The values in effect for the scope on {@code asOf}, stamped with the pack and override versions used. */
    public record EffectiveValues(LocalDate asOf, UUID legalEntityId, UUID locationId, Long packVersion,
            UUID packId, Integer overrideVersion, List<EffectiveValue> values) {
    }

    private final LegalParameterResolver resolver;
    private final LegalPackStore packs;
    private final BusinessClock clock;

    public LegalParameterViewService(LegalParameterResolver resolver, LegalPackStore packs, BusinessClock clock) {
        this.resolver = resolver;
        this.packs = packs;
        this.clock = clock;
    }

    @SaasTransactional(readOnly = true)
    public List<PackView> packs() {
        Long current = resolver.currentPack().map(LegalPack::version).orElse(null);
        return packs.publishedPacks(LegalPack.VN).stream()
                .map(p -> new PackView(p.id(), p.version(), p.title(), p.status(),
                        p.legalReferences() == null ? List.of() : Json.parse(p.legalReferences()),
                        p.publishedAt(), current != null && current == p.version()))
                .toList();
    }

    @SaasTransactional(readOnly = true)
    public EffectiveValues effective(LocalDate asOf, UUID legalEntityId, UUID locationId, String domain) {
        if (locationId != null && legalEntityId == null) {
            throw ApiException.unprocessable("legal-entity-required",
                    "A location scope needs the legal entity the location belongs to");
        }
        LocalDate date = asOf == null ? clock.today() : asOf;
        LegalPack pack = resolver.currentPack().orElse(null);
        Integer overrideVersion = resolver.activeSet().map(s -> s.version()).orElse(null);
        List<EffectiveValue> out = new ArrayList<>();
        for (ParamDefinition d : resolver.definitions().values()) {
            if (domain != null && !domain.equalsIgnoreCase(d.domainCode())) {
                continue;
            }
            DatedValue statutory = pack == null ? null : resolver.statutory(pack, d.key(), date).orElse(null);
            ParamOverride ov = d.overridable()
                    ? resolver.override(d.key(), legalEntityId, locationId, date).orElse(null) : null;
            Object value = null;
            String source = "NONE";
            Integer rows = null;
            if (d.isMap()) {
                if (statutory != null) {
                    source = "PACK";
                    rows = statutory.value() instanceof Map<?, ?> m && !m.isEmpty() ? m.size()
                            : packs.mapRowCount(statutory.id());
                }
                if (ov != null) {
                    source = "OVERRIDE";
                    value = ov.value();
                }
            } else if (pack != null) {
                var r = resolver.resolve(pack, d.key(), legalEntityId, locationId, date).orElse(null);
                if (r != null) {
                    value = r.value();
                    source = r.overridden() ? "OVERRIDE" : "PACK";
                }
            }
            out.add(new EffectiveValue(d.key(), d.domainCode(), d.valueType(), d.scalarType(), d.unit(),
                    d.overrideRule().name(), d.overrideScope() == null ? null : d.overrideScope().name(),
                    d.descriptionVi(), d.descriptionEn(), source, value,
                    statutory == null || d.isMap() ? null : statutory.value(),
                    statutory == null ? null : statutory.validFrom(), statutory == null ? null : statutory.validTo(),
                    statutory == null ? null : statutory.legalRef(), rows,
                    ov == null ? null : ov.level().name(), ov == null ? null : ov.id(),
                    ov == null ? null : ov.justification()));
        }
        return new EffectiveValues(date, legalEntityId, locationId, pack == null ? null : pack.version(),
                pack == null ? null : pack.id(), overrideVersion, out);
    }
}
