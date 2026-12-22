package vn.yourhrm.core.api;

import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * {@code core.ReorgActivated} (P-02 step 6, BR-CORE-013..015; Java name {@code OrgRestructured}): a reorganisation
 * package was activated, i.e. its org-unit versions start on {@code effectiveDate}. Published in-process in the
 * activation transaction and written to {@code core.outbox_event} as {@code core.ReorgActivated}.
 *
 * <p>Consumers: People maps the employees of a package with {@code employeeMappingCount} &gt; 0 through
 * {@link ReorgMappings} and replies {@code people.ReorgMappingCompleted}; the workflow engine re-resolves the
 * approvers of running instances whose snapshot names a manager of an affected unit (BR-CORE-058, Dev2); Payroll and
 * T&amp;A reprocess the periods from {@code effectiveDate} when {@code retro} (BR-CORE-015). Ids and dates only (D7).
 *
 * @param affectedOrgUnitIds every unit touched by the package (created, changed, moved, closed, merge/split targets)
 * @param createdOrgUnitIds  units that start existing on {@code effectiveDate}
 * @param closedOrgUnitIds   units closed by MERGE / SPLIT / DISSOLVE
 * @param movedOrgUnitIds    units whose ancestry changed (incl. descendants of a moved unit)
 * @param managerChangedOrgUnitIds units whose manager (user or position) changed: approver chains through them change
 * @param legalEntityIds     legal entities of the affected units
 * @param unitMappings       source unit to target unit of MERGE / SPLIT / DISSOLVE (where its people and seats went)
 * @param retro              effective before the activation day
 * @param payrollLockedThrough the latest locked payroll day of the affected legal entities at submit, if any
 */
public record OrgRestructured(UUID tenantId, UUID packageId, String packageCode, LocalDate effectiveDate,
        Set<UUID> affectedOrgUnitIds, Set<UUID> createdOrgUnitIds, Set<UUID> closedOrgUnitIds,
        Set<UUID> movedOrgUnitIds, Set<UUID> managerChangedOrgUnitIds, Set<UUID> legalEntityIds,
        List<UnitMapping> unitMappings, int employeeMappingCount, int positionMappingCount, boolean retro,
        LocalDate payrollLockedThrough) {

    public static final String TYPE = "core.ReorgActivated";

    public OrgRestructured {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(packageId, "packageId");
        Objects.requireNonNull(effectiveDate, "effectiveDate");
        affectedOrgUnitIds = Set.copyOf(affectedOrgUnitIds);
        createdOrgUnitIds = Set.copyOf(createdOrgUnitIds);
        closedOrgUnitIds = Set.copyOf(closedOrgUnitIds);
        movedOrgUnitIds = Set.copyOf(movedOrgUnitIds);
        managerChangedOrgUnitIds = Set.copyOf(managerChangedOrgUnitIds);
        legalEntityIds = Set.copyOf(legalEntityIds);
        unitMappings = List.copyOf(unitMappings);
    }

    /** Where a closed (merged / split / dissolved) unit went; {@code changeType} MERGE, SPLIT or DISSOLVE. */
    public record UnitMapping(UUID fromOrgUnitId, UUID toOrgUnitId, String changeType) {
    }
}
