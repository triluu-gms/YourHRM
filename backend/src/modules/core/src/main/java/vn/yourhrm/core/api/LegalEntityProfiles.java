package vn.yourhrm.core.api;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

/**
 * Read API of a legal entity's statutory attributes on a date (BR-CORE-002, IF-PAY-C-01): what Payroll needs for
 * contributions and declarations. Evaluated in the current {@code TenantContext}, without a user permission check
 * (system-to-system, like {@link JobCatalogue}).
 */
public interface LegalEntityProfiles {

    /**
     * The version in force on a date.
     *
     * @param siUnitCode       VSS unit code (mã đơn vị BHXH), null when not registered
     * @param oaOdRate         the TNLĐ-BNN employer rate decided for the legal entity, as a fraction (0.005 = 0.5%);
     *                         null = the statutory standard of the legal pack (BR-PAY-045)
     * @param oaOdDecisionRef  decision number and issuing body of a reduced rate
     */
    record Profile(UUID legalEntityId, String code, String legalNameVi, String taxCode, String siUnitCode,
            String taxAuthorityCode, String pitDeclarationFrequency, BigDecimal oaOdRate, String oaOdDecisionRef,
            LocalDate validFrom, LocalDate validTo) {
    }

    Optional<Profile> asOf(UUID legalEntityId, LocalDate date);
}
