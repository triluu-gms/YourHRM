package vn.yourhrm.support;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import vn.yourhrm.core.api.RetiredMasterDataReferences;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * A pretend module's {@link RetiredMasterDataReferences} that finds nothing, but fails for the tenants told to
 * (tests of CORE-P2-28: one tenant's notice job is retried or parked without touching the others).
 */
public class FlakyRetiredReferences implements RetiredMasterDataReferences {

    private static final Map<UUID, Integer> FAILURES = new ConcurrentHashMap<>();

    /** {@code times} failures for {@code tenant}; a negative number = always. */
    public static void failFor(UUID tenant, int times) {
        FAILURES.put(tenant, times);
    }

    public static void heal(UUID tenant) {
        FAILURES.remove(tenant);
    }

    @Override
    public String module() {
        return "rec";
    }

    @Override
    public List<Reference> find(Map<String, Set<String>> retired) {
        UUID tenant = TenantContext.current().tenantId();
        Integer left = FAILURES.get(tenant);
        if (left != null && left != 0) {
            if (left > 0) {
                FAILURES.put(tenant, left - 1);
            }
            throw new IllegalStateException("flaky references told to fail for " + tenant);
        }
        return List.of();
    }
}
