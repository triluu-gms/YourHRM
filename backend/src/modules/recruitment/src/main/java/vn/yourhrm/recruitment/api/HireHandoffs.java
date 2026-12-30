package vn.yourhrm.recruitment.api;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The hand-off pull API (D7, BRD 05 §7.3, P1/P4/P5): People pulls the P3 and P2 groups of a hand-off by
 * {@code hire_id} after it received {@link CandidateHired} / {@link InternalTransferAccepted} / {@link HireAmended},
 * and re-encrypts the P3 values under the PERSON key. In-process, People calls it from its consumer with the tenant
 * bound and no user (its service identity); with a user bound the caller needs {@code rec.hire.handoff_pull}. The
 * same package is served at {@code GET /api/v1/recruitment/hire-handoffs/{hireId}/package}. Every pull is audited.
 * Values are decrypted in memory only: never log or publish them.
 */
public interface HireHandoffs {

    /** The package of a live hand-off (PENDING / ACCEPTED); empty when unknown, withdrawn or cancelled. */
    Optional<HandoffPackage> pull(UUID hireId);

    record HandoffPackage(UUID hireId, int payloadVersion, String handoffType, UUID applicationId, UUID candidateId,
            UUID offerId, int offerVersion, PersonP3 person, Statutory statutory, Bank bank,
            Compensation compensation, List<DocumentRef> documents, List<ConsentRef> consents, Instant pulledAt) {
    }

    /** P3 person data: contacts and identity document (candidate + pre-boarding). */
    record PersonP3(String email, String phone, String address, String idDocType, String idDocNumber,
            String permanentAddress) {
    }

    /** Statutory group: personal tax code, SI number, dependants (free text until a structured form exists). */
    record Statutory(String taxCode, String siNumber, String dependants) {
    }

    record Bank(String bankCode, String branchName, String accountNumber, String holderName) {
    }

    /** The Compensation group of §7.3 from the accepted offer (P2, X-01). */
    record Compensation(String salaryBasis, BigDecimal baseSalaryAmount, BigDecimal agreedNetAmount,
            String currencyCode, BigDecimal probationPct, String allowancesJson, String bonusTermsJson,
            boolean outOfBand, UUID simLegalPackId, Integer simOverrideVersion, LocalDate effectiveDate) {
    }

    /** A Core document of the hire with its verification status (P4). */
    record DocumentRef(UUID documentId, String kind, String itemTypeCode, String verificationStatus,
            boolean sensitive) {
    }

    /** A consent / legal-basis reference to re-purpose under employment in the SaaS registry (P5). */
    record ConsentRef(UUID consentRefId, String purposeCode, UUID consentRecordId, String legalBasisCode,
            String cachedStatus) {
    }
}
