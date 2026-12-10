package vn.yourhrm.saas.internal.domain.entitlement;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/**
 * One row of {@code saas.entitlement} (Pattern A, BR-SAAS-008): a feature, module or limit of the tenant, for the
 * whole tenant ({@code legalEntityId} null) or one legal entity.
 *
 * @param limitValue for {@code limit.*} keys; null otherwise
 * @param validTo    exclusive; null = open-ended
 */
public record EntitlementRow(String featureKey, UUID legalEntityId, boolean enabled, BigDecimal limitValue,
        String source, LocalDate validFrom, LocalDate validTo) {

    public static final String LIMIT_PREFIX = "limit.";
    public static final String MODULE_PREFIX = "module.";

    public boolean isLimit() {
        return featureKey.startsWith(LIMIT_PREFIX);
    }
}
