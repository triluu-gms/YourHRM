package vn.yourhrm.people.api;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

/**
 * Port to pull the P3 and compensation groups of a Recruitment hand-off by {@code hireId} (D7, BRD 05 §7.3, IN-11):
 * {@code rec.CandidateHired} itself carries no P3 and no salary. People cannot depend on the Recruitment module
 * (Recruitment depends on People), so the port is People's and an adapter outside People implements it over
 * {@code vn.yourhrm.recruitment.api.HireHandoffs} (P2C-INTEGRATE: {@code vn.yourhrm.integration.RecruitmentHireHandoffSource}
 * in the app module). The adapter pulls under People's service identity (no user bound): People has already checked
 * {@code hr.employment.create} for the hire. Values are in memory only: never log or publish them.
 *
 * <p>Fallback {@link #NONE}: nothing to pull; HR enters the identifiers and the salary in the hire form.
 */
public interface HireHandoffSource {

    /** The package of a live hand-off; empty when unknown, withdrawn or not available. */
    Optional<Package> pull(UUID hireId);

    /** @param idDocType CCCD / PASSPORT / CMND (People's national id types) */
    record Package(UUID hireId, String email, String phone, String idDocType, String idDocNumber, String taxCode,
            String siNumber, Compensation compensation) {
    }

    /** The compensation group of the accepted offer (P2, X-01). {@code salaryBasis}: GROSS or NET. */
    record Compensation(String salaryBasis, BigDecimal baseSalaryAmount, BigDecimal agreedNetAmount,
            String currencyCode, BigDecimal probationPct, LocalDate effectiveDate) {
    }

    HireHandoffSource NONE = new HireHandoffSource() {
        @Override
        public Optional<Package> pull(UUID hireId) {
            return Optional.empty();
        }

        @Override
        public String toString() {
            return "HireHandoffSource.NONE (no Recruitment pull adapter)";
        }
    };
}
