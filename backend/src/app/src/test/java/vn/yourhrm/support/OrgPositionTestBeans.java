package vn.yourhrm.support;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import vn.yourhrm.core.api.EmploymentPlacements;
import vn.yourhrm.core.api.OrgUnitMembers;
import vn.yourhrm.core.api.PositionHolders;
import vn.yourhrm.people.api.IntegrationInbox;
import vn.yourhrm.people.api.ReorgActivations;

/**
 * Stand-ins for People's position holders and org unit members (Core SPIs) so Core's position and reorg tests can fill
 * seats and staff units with made-up employments. Keyed by position / unit id, which are unique across tenants. The
 * made-up employments do not exist in {@code hr}, so People's reorg mapping run is switched off here (the tests deliver
 * {@code people.ReorgMappingCompleted} themselves); {@code vn.yourhrm.people.ReorgMappingIT} covers the real chain.
 */
@TestConfiguration
public class OrgPositionTestBeans {

    public static final Map<UUID, List<PositionHolders.Holder>> HOLDERS = new ConcurrentHashMap<>();
    public static final Map<UUID, List<OrgUnitMembers.Member>> MEMBERS = new ConcurrentHashMap<>();
    /** Employment id → job title / org unit (CORE-P2-41 user lookup labels). */
    public static final Map<UUID, EmploymentPlacements.Placement> PLACEMENTS = new ConcurrentHashMap<>();

    @Bean
    @Primary
    PositionHolders testPositionHolders() {
        return (ids, asOf) -> {
            Map<UUID, List<PositionHolders.Holder>> out = new HashMap<>();
            for (UUID id : ids) {
                List<PositionHolders.Holder> h = HOLDERS.get(id);
                if (h != null) {
                    out.put(id, new ArrayList<>(h));
                }
            }
            return out;
        };
    }

    @Bean
    @Primary
    ReorgActivations noPeopleReorgRun() {
        return (eventId, packageId, packageCode, effectiveDate) -> IntegrationInbox.Outcome.SKIPPED;
    }

    @Bean
    @Primary
    OrgUnitMembers testOrgUnitMembers() {
        return (unit, on) -> List.copyOf(MEMBERS.getOrDefault(unit, List.of()));
    }

    @Bean
    @Primary
    EmploymentPlacements testEmploymentPlacements() {
        return (ids, asOf) -> {
            Map<UUID, EmploymentPlacements.Placement> out = new HashMap<>();
            for (UUID id : ids) {
                EmploymentPlacements.Placement p = PLACEMENTS.get(id);
                if (p != null) {
                    out.put(id, p);
                }
            }
            return out;
        };
    }
}
