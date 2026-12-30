package vn.yourhrm.people.internal.infra.position;

import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.OrgStructure;
import vn.yourhrm.core.api.Positions;
import vn.yourhrm.people.api.OrgStructureLookup;

/**
 * {@link OrgStructureLookup} over Core's published read APIs (CORE-P2-39; BR-PPL-031, US-PPL-033/034): org units from
 * {@link OrgStructure}, positions from {@link Positions}, both as of the date. Replaces the {@code NONE} stub, so an
 * assignment's org unit and position are validated against Core and a manager can be derived up the position
 * hierarchy. System-to-system, current tenant.
 */
@Component
class CoreOrgStructureLookup implements OrgStructureLookup {

    private final OrgStructure org;
    private final Positions positions;

    CoreOrgStructureLookup(OrgStructure org, Positions positions) {
        this.org = org;
        this.positions = positions;
    }

    @Override
    public boolean available() {
        return true;
    }

    @Override
    public Optional<OrgUnitRef> orgUnit(UUID orgUnitId, LocalDate asOf) {
        return org.find(orgUnitId, asOf)
                .map(u -> new OrgUnitRef(u.id(), u.legalEntityId(), u.locationId(), u.active()));
    }

    @Override
    public Optional<PositionRef> position(UUID positionId, LocalDate asOf) {
        return positions.find(positionId, asOf).map(p -> new PositionRef(p.id(), p.orgUnitId(), p.legalEntityId(),
                p.jobTitleId(), p.reportsToPositionId(), p.status()));
    }

    @Override
    public String toString() {
        return "CoreOrgStructureLookup (core.api.OrgStructure + Positions)";
    }
}
