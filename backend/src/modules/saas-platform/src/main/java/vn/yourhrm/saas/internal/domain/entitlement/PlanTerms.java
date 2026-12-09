package vn.yourhrm.saas.internal.domain.entitlement;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * What the tenant's current subscription buys ({@code saas.plan_version} behind the TRIAL / ACTIVE / PAST_DUE
 * {@code saas.subscription}).
 *
 * @param modules  module codes, e.g. {@code core}, {@code hr}, {@code pay}
 * @param features feature key → on/off, keys as stored in the plan version
 * @param limits   limit name without the {@code limit.} prefix → value, e.g. {@code legal_entities → 5}
 */
public record PlanTerms(UUID subscriptionId, String subscriptionStatus, String planCode, int planVersion,
        List<String> modules, Map<String, Boolean> features, Map<String, BigDecimal> limits) {

    public PlanTerms {
        modules = List.copyOf(modules);
        features = Map.copyOf(features);
        limits = Map.copyOf(limits);
    }
}
