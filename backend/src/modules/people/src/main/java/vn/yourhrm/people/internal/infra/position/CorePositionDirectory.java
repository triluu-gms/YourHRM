package vn.yourhrm.people.internal.infra.position;

import java.time.LocalDate;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.Positions;
import vn.yourhrm.core.api.Positions.PositionInfo;
import vn.yourhrm.core.api.Settings;
import vn.yourhrm.people.api.PositionDirectory;

/**
 * {@link PositionDirectory} over Core's published positions (BR-PPL-038, BR-CORE-022/023/024): the FTE budget and
 * status from {@link Positions}, the effective {@code core.position_control} of the position's legal entity on the
 * date from {@link Settings} (OFF when the setting cannot be read). System-to-system, current tenant.
 */
@Component
class CorePositionDirectory implements PositionDirectory {

    static final String POSITION_CONTROL = "core.position_control";

    private final Positions positions;
    private final Settings settings;

    CorePositionDirectory(Positions positions, Settings settings) {
        this.positions = positions;
        this.settings = settings;
    }

    @Override
    public boolean available() {
        return true;
    }

    @Override
    public Map<UUID, PositionBudget> budgets(Collection<UUID> positionIds, LocalDate asOf) {
        Map<UUID, PositionBudget> out = new LinkedHashMap<>();
        if (positionIds.isEmpty()) {
            return out;
        }
        Map<UUID, String> modes = new HashMap<>();
        for (PositionInfo p : positions.find(positionIds, asOf)) {
            out.put(p.id(), budget(p, modes, asOf));
        }
        return out;
    }

    @Override
    public List<PositionBudget> ofOrgUnit(UUID orgUnitId, LocalDate asOf) {
        Map<UUID, String> modes = new HashMap<>();
        return positions.inOrgUnit(orgUnitId, asOf).stream().map(p -> budget(p, modes, asOf)).toList();
    }

    private PositionBudget budget(PositionInfo p, Map<UUID, String> modes, LocalDate asOf) {
        String mode = p.legalEntityId() == null ? controlMode(null, asOf)
                : modes.computeIfAbsent(p.legalEntityId(), le -> controlMode(le, asOf));
        return new PositionBudget(p.id(), p.code(), p.title(), p.legalEntityId(), p.orgUnitId(), p.fteBudget(),
                p.status(), mode);
    }

    private String controlMode(UUID legalEntityId, LocalDate asOf) {
        try {
            String v = settings.stringValue(POSITION_CONTROL, new Settings.Scope(legalEntityId, null), asOf);
            return v == null ? "OFF" : v;
        } catch (RuntimeException e) {
            return "OFF";
        }
    }
}
