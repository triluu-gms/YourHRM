package vn.yourhrm.core.api;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Read API of the payer bank accounts of legal entities (BR-CORE-002, US-CORE-005, IF-CORE-P-01;
 * {@code core.legal_entity_bank_account}) for the modules that reference them, such as the payer account of a
 * payroll pay group. Evaluated in the current {@code TenantContext}, without a user permission check
 * (system-to-system, like {@link JobCatalogue}). The account number is P3 and is never returned here, only its last
 * four digits.
 */
public interface LegalEntityBankAccounts {

    /** Purposes of an account ({@code purpose}). */
    String SALARY = "SALARY";
    String GENERAL = "GENERAL";

    /**
     * @param purpose   SALARY, SI, TAX, TRADE_UNION or GENERAL
     * @param isDefault the default account of the legal entity for its purpose
     * @param status    ACTIVE or INACTIVE
     */
    record BankAccount(UUID id, UUID legalEntityId, String bankCode, String branchCode, String accountNoLast4,
            String accountName, String currencyCode, String purpose, boolean isDefault, String status) {

        public boolean active() {
            return "ACTIVE".equals(status);
        }
    }

    /** The account, or empty when it does not exist in the tenant. */
    Optional<BankAccount> find(UUID id);

    /** Every account of the legal entity, defaults first. */
    List<BankAccount> ofLegalEntity(UUID legalEntityId);

    /**
     * The decrypted number of an ACTIVE account, for the payer record of a bank payment file only (Payroll US-PAY-100,
     * decision P16-01). The account number is P3: the caller never logs, publishes or persists it in clear and audits
     * the file it builds. Empty when the account is unknown or inactive.
     */
    default Optional<String> payerAccountNumber(UUID id) {
        return Optional.empty();
    }
}
