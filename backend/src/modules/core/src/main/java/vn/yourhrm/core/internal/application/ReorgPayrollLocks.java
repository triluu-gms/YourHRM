package vn.yourhrm.core.internal.application;

import java.time.LocalDate;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.LegalEntityPayrollLocks;
import vn.yourhrm.core.internal.application.ReorgStore.Change;
import vn.yourhrm.core.internal.application.ReorgStore.Pkg;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * BR-CORE-015 / CORE-P2-04 (D-core-02 (b)): a reorganisation package may not take effect inside a payroll period that
 * Payroll has locked for one of the affected legal entities (C-16, IF-PAY-P-20, implemented by Payroll's
 * {@code LegalEntityPayLockService}; without Payroll nothing is locked). The period must be unlocked first. Checked
 * by the impact analysis (blocking issue), at submit and again at activation (Payroll may lock in between).
 */
@Component
class ReorgPayrollLocks {

    /** The error code of a package crossing a locked payroll period. */
    static final String LOCKED = "reorg-period-locked";

    private final ObjectProvider<LegalEntityPayrollLocks> locks;
    private final OrgUnitService orgUnits;

    ReorgPayrollLocks(ObjectProvider<LegalEntityPayrollLocks> locks, OrgUnitService orgUnits) {
        this.locks = locks;
        this.orgUnits = orgUnits;
    }

    /** The package's legal entity and those of the units its changes touch (as of the effective date). */
    Set<UUID> legalEntities(Pkg p, List<Change> changes) {
        Set<UUID> les = new LinkedHashSet<>();
        if (p.legalEntityId() != null) {
            les.add(p.legalEntityId());
        }
        for (Change c : changes) {
            if (c.orgUnitId() != null) {
                orgUnits.findAt(c.orgUnitId(), p.effectiveDate()).ifPresent(v -> les.add(v.legalEntityId()));
            }
        }
        return les;
    }

    /** The latest locked payroll day of the affected legal entities, or {@code null}. */
    LocalDate lockedThrough(Pkg p, List<Change> changes) {
        LegalEntityPayrollLocks l = locks.getIfAvailable(() -> LegalEntityPayrollLocks.NONE);
        LocalDate max = null;
        for (UUID le : legalEntities(p, changes)) {
            Optional<LocalDate> d = l.lockedThrough(le, p.effectiveDate());
            if (d.isPresent() && (max == null || d.get().isAfter(max))) {
                max = d.get();
            }
        }
        return max;
    }

    static boolean crosses(LocalDate effectiveDate, LocalDate lockedThrough) {
        return lockedThrough != null && !effectiveDate.isAfter(lockedThrough);
    }

    /** 409 {@value #LOCKED} when the package takes effect on or before a locked payroll day. */
    void requireUnlocked(Pkg p, List<Change> changes) {
        LocalDate through = lockedThrough(p, changes);
        if (crosses(p.effectiveDate(), through)) {
            throw new ApiException(HttpStatus.CONFLICT, LOCKED, "Payroll of an affected legal entity is locked through "
                    + through + "; package " + p.code() + " cannot take effect on " + p.effectiveDate()
                    + " (unlock the payroll period first, BR-CORE-015)",
                    Map.of("lockedThrough", through.toString(), "effectiveDate", p.effectiveDate().toString()));
        }
    }
}
