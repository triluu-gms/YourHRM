package vn.yourhrm.core.api;

import java.time.LocalDate;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * {@code core.ReorgRetroActivated} (BR-CORE-015, CORE-P2-04 / D-core-02): a retroactive reorganisation package was
 * activated, so the attendance and payroll periods of {@code legalEntityIds} from {@code affectedFrom} through
 * {@code affectedThrough} were computed on the old structure. Payroll and T&amp;A reprocess (retro) those periods.
 * None of them is locked: a package crossing a locked payroll period is refused (409 {@code reorg-period-locked}).
 * Published in-process in the activation transaction and written to {@code core.outbox_event}. Ids and dates only (D7).
 *
 * @param affectedFrom    the package's effective date
 * @param affectedThrough the day before the activation day
 */
public record ReorgRetroActivated(UUID tenantId, UUID packageId, String packageCode, Set<UUID> legalEntityIds,
        Set<UUID> affectedOrgUnitIds, LocalDate affectedFrom, LocalDate affectedThrough) {

    public static final String TYPE = "core.ReorgRetroActivated";

    public ReorgRetroActivated {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(packageId, "packageId");
        Objects.requireNonNull(affectedFrom, "affectedFrom");
        Objects.requireNonNull(affectedThrough, "affectedThrough");
        legalEntityIds = Set.copyOf(legalEntityIds);
        affectedOrgUnitIds = Set.copyOf(affectedOrgUnitIds);
    }
}
