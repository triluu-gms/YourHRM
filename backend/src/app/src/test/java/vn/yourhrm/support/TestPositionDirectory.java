package vn.yourhrm.support;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import vn.yourhrm.people.api.PositionDirectory;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Dev1 ppl-p2: fake of Core's positions for People (BR-PPL-038) until {@code core.api.Positions} is integrated
 * (PPL-INTEGRATE). Tests register positions per tenant with {@link #define}; tenants without any see none.
 */
public class TestPositionDirectory implements PositionDirectory {

    private static final Map<UUID, Map<UUID, PositionBudget>> BY_TENANT = new ConcurrentHashMap<>();

    public static void define(UUID tenant, UUID positionId, String code, UUID legalEntityId, UUID orgUnitId,
            BigDecimal fteBudget, String status, String controlMode) {
        BY_TENANT.computeIfAbsent(tenant, t -> new ConcurrentHashMap<>()).put(positionId,
                new PositionBudget(positionId, code, "Vị trí " + code, legalEntityId, orgUnitId, fteBudget, status,
                        controlMode));
    }

    private static Map<UUID, PositionBudget> mine() {
        return BY_TENANT.getOrDefault(TenantContext.current().tenantId(), Map.of());
    }

    @Override
    public boolean available() {
        return true;
    }

    @Override
    public Map<UUID, PositionBudget> budgets(Collection<UUID> positionIds, LocalDate asOf) {
        Map<UUID, PositionBudget> out = new LinkedHashMap<>();
        positionIds.forEach(id -> {
            PositionBudget b = mine().get(id);
            if (b != null) {
                out.put(id, b);
            }
        });
        return out;
    }

    @Override
    public List<PositionBudget> ofOrgUnit(UUID orgUnitId, LocalDate asOf) {
        return mine().values().stream().filter(b -> orgUnitId.equals(b.orgUnitId())).toList();
    }
}
