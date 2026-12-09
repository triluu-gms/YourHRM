package vn.yourhrm.saas.internal.domain.entitlement;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.Collections;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;

/**
 * The resolved capabilities of a tenant (and optionally one of its legal entities) on a date (BR-SAAS-008/091,
 * decision R2-18). Resolution, most specific last:
 * <ol>
 *   <li>the current plan version: {@code module.<code>} for every module, its features, its limits as
 *       {@code limit.<name>};</li>
 *   <li>tenant-wide {@code saas.entitlement} rows (PLAN / ADDON / OVERRIDE / TRIAL) replace the plan's answer for
 *       their key;</li>
 *   <li>rows of the requested legal entity replace the tenant-wide answer;</li>
 *   <li>baseline capabilities are always on, whatever the plan or an override says (R2-18: a plan or override can
 *       never take them away).</li>
 * </ol>
 * A {@code limit.*} key holds a number: its {@code limit_value}, or 0 when the row disables it.
 */
public record Capabilities(LocalDate asOf, UUID legalEntityId, PlanTerms plan, Map<String, Feature> features,
        Map<String, Limit> limits) {

    public static final String SOURCE_PLAN = "PLAN";
    public static final String SOURCE_BASELINE = "BASELINE";

    public record Feature(boolean enabled, String source) {
    }

    public record Limit(BigDecimal value, String source) {
    }

    public Capabilities {
        features = Collections.unmodifiableMap(new TreeMap<>(features));      // sorted by key for stable output
        limits = Collections.unmodifiableMap(new TreeMap<>(limits));
    }

    public boolean isEnabled(String featureKey) {
        Feature f = features.get(featureKey);
        return f != null && f.enabled();
    }

    public Optional<BigDecimal> limit(String limitKey) {
        return Optional.ofNullable(limits.get(limitKey)).map(Limit::value);
    }

    public static Capabilities resolve(LocalDate asOf, UUID legalEntityId, PlanTerms plan,
            Collection<EntitlementRow> rows, Collection<String> baseline) {
        Map<String, Feature> features = new TreeMap<>();
        Map<String, Limit> limits = new TreeMap<>();
        if (plan != null) {
            plan.modules().forEach(m -> features.put(EntitlementRow.MODULE_PREFIX + m, new Feature(true, SOURCE_PLAN)));
            plan.features().forEach((k, on) -> features.put(k, new Feature(Boolean.TRUE.equals(on), SOURCE_PLAN)));
            plan.limits().forEach((k, v) -> limits.put(EntitlementRow.LIMIT_PREFIX + k, new Limit(v, SOURCE_PLAN)));
        }
        rows.stream().filter(r -> r.legalEntityId() == null).forEach(r -> apply(r, features, limits));
        if (legalEntityId != null) {
            rows.stream().filter(r -> legalEntityId.equals(r.legalEntityId())).forEach(r -> apply(r, features, limits));
        }
        baseline.forEach(k -> features.put(k, new Feature(true, SOURCE_BASELINE)));
        return new Capabilities(asOf, legalEntityId, plan, features, limits);
    }

    private static void apply(EntitlementRow r, Map<String, Feature> features, Map<String, Limit> limits) {
        if (r.isLimit()) {
            BigDecimal v = !r.enabled() ? BigDecimal.ZERO : r.limitValue();
            if (v == null) {
                limits.remove(r.featureKey());          // enabled without a value: no limit
            } else {
                limits.put(r.featureKey(), new Limit(v, r.source()));
            }
        } else {
            features.put(r.featureKey(), new Feature(r.enabled(), r.source()));
        }
    }
}
