package vn.yourhrm.payroll.internal.application.opening;

import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.infra.opening.OpeningStore;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * The lock of the payroll opening balances (US-PAY-107, BR-PAY-122): once a REGULAR run of the legal entity is
 * approved (APPROVED, PAID or CLOSED), its opening balances ({@code OB_YTD_PAYROLL}, {@code OB_SI_HISTORY},
 * {@code OB_LOAN}) can neither be loaded nor rolled back; corrections become audited adjustments (P12-07). Checked
 * by the import types of Payroll in their own transactions. Runs in the caller's transaction.
 */
@Component
public class OpeningBalanceGate {

    private final OpeningStore store;

    OpeningBalanceGate(OpeningStore store) {
        this.store = store;
    }

    /** The period of the first approved REGULAR run of the legal entity, empty while the balances are open. */
    public Optional<LocalDate> lockedSince(UUID legalEntityId) {
        return legalEntityId == null ? Optional.empty() : store.firstApprovedRegular(legalEntityId);
    }

    public void requireOpen(UUID legalEntityId) {
        Optional<LocalDate> since = lockedSince(legalEntityId);
        if (since.isPresent()) {
            throw ApiException.conflict("opening-balance-locked", "The payroll opening balances of the legal entity"
                    + " are locked: the regular run of " + since.get() + " is approved");
        }
    }

    /** The undo blocker text when locked, else empty. */
    public Optional<String> blocker(UUID legalEntityId) {
        return lockedSince(legalEntityId).map(m -> "The regular payroll run of " + m + " is approved: the opening"
                + " balances are locked");
    }
}
