package vn.yourhrm.core.api;

import java.time.LocalDate;
import java.util.Collection;
import java.util.Map;
import java.util.UUID;

/**
 * Read API of the code and name of org units and cost centres (BR-CORE-010, BR-CORE-015), for reports of other
 * modules that keep only the soft ids (e.g. the payroll register, BR-PAY-075). Evaluated in the current
 * {@code TenantContext}, without a user permission check (system-to-system, like {@link LegalEntityProfiles}): the
 * caller has already decided the user may see the rows that carry these ids. Unknown ids are left out of the result.
 */
public interface OrgStructureLabels {

    /** Code and name ({@code name_vi}; for a cost centre its only name) of an org unit or cost centre. */
    record Label(UUID id, String code, String name) {
    }

    /** The org units with the name of the version in force on {@code asOf} (else their latest version). */
    Map<UUID, Label> orgUnits(Collection<UUID> ids, LocalDate asOf);

    /** The cost centres. */
    Map<UUID, Label> costCentres(Collection<UUID> ids);
}
