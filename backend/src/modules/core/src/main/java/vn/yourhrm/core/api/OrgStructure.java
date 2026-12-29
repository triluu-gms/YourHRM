package vn.yourhrm.core.api;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Read API of the effective-dated org tree for other modules (CORE-P2-39; BR-CORE-010/011, P-05 lookups; People's
 * {@code OrgStructureLookup}, subtree filters such as {@code AppraisalCycleService}). Every method answers "as of" a
 * business date: the {@code core.org_unit_version} whose {@code [valid_from, valid_to)} covers the date.
 *
 * <p>Evaluated in the current {@code TenantContext}, without a user permission check (system-to-system, like
 * {@link Positions} and {@link OrgStructureLabels}): the caller applies its own authorisation. Unknown ids, or units
 * without a version on the date, are simply absent (empty / left out); nothing throws for them. Each call is one
 * indexed query (NFR-CORE-003), cheap enough for a per-assignment check; use the bulk {@link #find(Collection,
 * LocalDate)} for lists.
 *
 * <p>A unit closed from a date still has a version (status {@code CLOSED}) from that date: it is returned with
 * {@link OrgUnitInfo#active()} false. New assignments should only target active units.
 */
public interface OrgStructure {

    /**
     * One org unit as of a date.
     *
     * @param name              {@code name_vi} of the version
     * @param typeCode          the org unit type code (COMPANY, DIVISION, DEPARTMENT …)
     * @param parentId          null for the root of a legal entity
     * @param managerUserId     the managing user set on the unit (P1), if any
     * @param managerPositionId the manager position (P2), if any; its holder comes from People
     * @param status            ACTIVE or CLOSED
     * @param depth             1 for a root
     * @param validFrom         start of the version in force
     * @param validTo           end (exclusive) of the version in force, null = open
     */
    record OrgUnitInfo(UUID id, String code, String name, String nameEn, UUID typeId, String typeCode,
            UUID legalEntityId, UUID parentId, UUID locationId, UUID costCentreId, UUID managerUserId,
            UUID managerPositionId, String status, int depth, LocalDate validFrom, LocalDate validTo) {

        /** The unit exists and is not closed on the date. */
        public boolean active() {
            return "ACTIVE".equals(status);
        }
    }

    /** The unit as of {@code asOf}; empty when it has no version on that date. */
    default Optional<OrgUnitInfo> find(UUID orgUnitId, LocalDate asOf) {
        return Optional.ofNullable(find(List.of(orgUnitId), asOf).get(orgUnitId));
    }

    /** Bulk {@link #find(UUID, LocalDate)}: units without a version on the date are left out. */
    Map<UUID, OrgUnitInfo> find(Collection<UUID> orgUnitIds, LocalDate asOf);

    /**
     * Ids of the unit and all its descendants as of {@code asOf} (closed units included: filter with
     * {@link #find} if needed). Empty when the unit has no version on the date.
     */
    Set<UUID> subtreeIds(UUID orgUnitId, LocalDate asOf);

    /** True when {@code orgUnitId} is {@code ancestorId} or below it as of {@code asOf}. */
    boolean isInSubtree(UUID orgUnitId, UUID ancestorId, LocalDate asOf);

    /**
     * The ancestors of a unit as of {@code asOf}, nearest first (parent, grandparent … root); the unit itself is not
     * included. Empty for a root or a unit without a version on the date.
     */
    List<OrgUnitInfo> ancestors(UUID orgUnitId, LocalDate asOf);

    /**
     * The nearest unit, starting with the unit itself and walking up, that has a manager (user or position) as of
     * {@code asOf}; empty when none has. Both manager fields of that unit are returned; the caller decides which one
     * wins (People: the holder of {@code managerPositionId}, else {@code managerUserId}).
     */
    Optional<OrgUnitInfo> nearestManagedUnit(UUID orgUnitId, LocalDate asOf);

    /** The units of a legal entity as of {@code asOf}, in tree order (path). Closed units only when asked. */
    List<OrgUnitInfo> byLegalEntity(UUID legalEntityId, LocalDate asOf, boolean includeClosed);
}
