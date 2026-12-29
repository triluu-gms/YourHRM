package vn.yourhrm.people.api;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Read API of salary bank accounts for Payroll's bank file (US-PPL-032: "Payroll reads the account number through the
 * API"; IF-PAY-C bank file). Returns the person's ACTIVE accounts valid on {@code asOf} with the decrypted account
 * number. A system interface: the calling module authorises its own operation (payroll run) and must never log,
 * publish or persist the number outside its encrypted bank-file pipeline. Runs in the caller's tenant context.
 */
public interface PayeeBankAccounts {

    /** Ordered: split accounts by priority, the REMAINDER (default) account last. */
    List<PayeeBankAccount> activeAccounts(UUID personId, LocalDate asOf);

    /**
     * Which of {@code personIds} have at least one ACTIVE account valid on {@code asOf}: the same rule as
     * {@link #activeAccounts}, in one query and without decrypting anything (Payroll's BANK_MISSING run check,
     * BR-PAY-074).
     */
    Set<UUID> personsWithActiveAccount(Collection<UUID> personIds, LocalDate asOf);

    /**
     * How many ACTIVE accounts valid on {@code asOf} each of {@code personIds} has (persons without one are absent):
     * the same rule as {@link #activeAccounts}. Payroll blocks the employees above the split-pay limit of BR-PAY-111
     * (decision PAY-P2-25). The default asks {@link #activeAccounts} per person; implementations count without
     * decrypting.
     */
    default Map<UUID, Integer> activeAccountCounts(Collection<UUID> personIds, LocalDate asOf) {
        Map<UUID, Integer> out = new HashMap<>();
        for (UUID p : personIds) {
            int n = activeAccounts(p, asOf).size();
            if (n > 0) {
                out.put(p, n);
            }
        }
        return out;
    }

    record PayeeBankAccount(UUID bankAccountId, String bankCode, String branchCode, String accountNo,
            String holderName, String currencyCode, String splitType, BigDecimal splitValue, int priority) {
    }
}
