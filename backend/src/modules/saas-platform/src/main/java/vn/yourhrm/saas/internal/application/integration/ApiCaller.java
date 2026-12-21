package vn.yourhrm.saas.internal.application.integration;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;

/**
 * The authenticated API client of a public API request (BR-SAAS-055/056), bound for the request next to the
 * {@code TenantContext} of its tenant. It never comes from a header, only from a verified credential.
 *
 * @param legalEntityIds     empty = every legal entity of the tenant
 * @param rateLimitPerMinute null = the tenant / plan default
 * @param dailyQuota         null = the tenant / plan default
 */
public record ApiCaller(UUID tenantId, UUID apiClientId, String clientId, String name, Set<String> scopes,
        Set<UUID> legalEntityIds, Integer rateLimitPerMinute, Integer dailyQuota) {

    private static final ScopedValue<ApiCaller> CURRENT = ScopedValue.newInstance();

    public boolean has(String scope) {
        return scopes.contains(scope);
    }

    public static Optional<ApiCaller> optional() {
        return CURRENT.isBound() ? Optional.of(CURRENT.get()) : Optional.empty();
    }

    public static ApiCaller current() {
        return optional().orElseThrow(() -> new IllegalStateException("No API client bound"));
    }

    public static <T> T callWith(ApiCaller caller, Callable<T> op) throws Exception {
        return ScopedValue.where(CURRENT, caller).call(op::call);
    }
}
