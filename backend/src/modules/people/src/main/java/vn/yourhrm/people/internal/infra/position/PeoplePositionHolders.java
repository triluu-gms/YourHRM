package vn.yourhrm.people.internal.infra.position;

import java.time.LocalDate;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.OrgUnitMembers;
import vn.yourhrm.core.api.PositionHolders;
import vn.yourhrm.people.internal.application.position.PositionIncumbencyService;

/**
 * People's implementation of Core's {@link PositionHolders} (BR-CORE-016/023/024) and {@link OrgUnitMembers}
 * (BR-CORE-014, C-10) SPIs over {@link PositionIncumbencyService} (BR-PPL-038): current assignment versions of
 * employments that are not cancelled or terminated, any assignment type (a concurrent line holds its seat with its
 * FTE). Display data only (D7). Each call runs in a read-only People transaction for the current tenant.
 */
@Component
class PeoplePositionHolders implements PositionHolders, OrgUnitMembers {

    private final PositionIncumbencyService incumbency;

    PeoplePositionHolders(PositionIncumbencyService incumbency) {
        this.incumbency = incumbency;
    }

    @Override
    public Map<UUID, List<Holder>> holders(Collection<UUID> positionIds, LocalDate asOf) {
        Map<UUID, List<Holder>> out = new LinkedHashMap<>();
        incumbency.holders(positionIds, asOf).forEach((position, list) -> out.put(position, list.stream()
                .map(h -> new Holder(h.employmentId(), h.employeeNo(), h.displayName(), h.fte(), h.assignmentType(),
                        h.photoDocumentId()))
                .toList()));
        return out;
    }

    @Override
    public List<Member> activeIn(UUID orgUnitId, LocalDate on) {
        return incumbency.members(orgUnitId, on).stream()
                .map(m -> new Member(m.employmentId(), m.assignmentKey(), m.employeeNo(), m.displayName(),
                        m.positionId()))
                .toList();
    }
}
