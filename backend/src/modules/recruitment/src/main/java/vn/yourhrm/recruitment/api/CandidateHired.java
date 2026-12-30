package vn.yourhrm.recruitment.api;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * {@code rec.CandidateHired}, hand-off payload v1 (REC-P1, BR-REC-050, BRD 05 §7.3): one per {@code hireId}
 * (idempotency key; a re-send carries the same id), to People only (R2-02 §5 #24). People creates the person,
 * employment, assignment, draft contract and salary record, and answers with {@code people.HireHandoffProcessed}.
 *
 * <p>Payload minimisation (D7, DESIGN §9.1): no P3 value at all (identity document, tax code, SI number, bank
 * account, contact data, dependants' ids, health). People pulls the groups listed in {@link #availableGroups()} from
 * {@link HireHandoffs#pull} by {@code hireId} under its own service identity. Provisional decision D-rec-dev4-01: the
 * Compensation group (salary amounts, P2) is pulled too, so the outbox and the bus hold no salary either.
 *
 * @param matchedPersonId     an existing People person (rehire / former employee, C14), else null
 * @param availableGroups     groups to pull: PERSON_P3, STATUTORY, BANK, COMPENSATION, DOCUMENTS, CONSENTS
 * @param consentRefIds       {@code rec.candidate_consent_ref} ids to re-purpose under employment (P5)
 */
public record CandidateHired(UUID tenantId, UUID legalEntityId, UUID hireId, UUID applicationId, UUID candidateId,
        UUID offerId, int offerVersion, UUID requisitionId, UUID matchedPersonId, UUID matchedEmploymentId,
        Person person, Assignment assignment, boolean workPermitRequired, String workPermitStatusCode,
        String hrOverrideReason, Context context, List<String> availableGroups, List<UUID> consentRefIds)
        implements HireEvent {

    public static final String TYPE = "rec.CandidateHired";

    /** Non-P3 person data (names are P1, birth date P2). */
    public record Person(String familyName, String middleName, String givenName, String fullName,
            LocalDate birthDate, String genderCode, String nationalityCode) {
    }

    /** The Assignment group of §7.3, from the accepted offer. */
    public record Assignment(UUID orgUnitId, UUID positionId, UUID jobTitleId, UUID gradeId, String jobLevelCode,
            UUID workLocationId, UUID managerEmploymentId, String employmentType, BigDecimal fte,
            LocalDate startDate, String contractTypeCode, Integer contractTermMonths, Integer probationDays,
            LocalDate probationEndDate, String postProbationContractTypeCode, Integer postProbationTermMonths) {
    }

    /** Recruitment context (history at People). */
    public record Context(String sourceChannel, UUID referralId, UUID referrerEmploymentId, UUID recruiterUserId,
            Instant hireDecidedAt, Integer timeToHireDays) {
    }

    public CandidateHired {
        availableGroups = availableGroups == null ? List.of() : List.copyOf(availableGroups);
        consentRefIds = consentRefIds == null ? List.of() : List.copyOf(consentRefIds);
    }

    @Override
    public String eventType() {
        return TYPE;
    }

    @Override
    public String aggregateType() {
        return "hire_handoff";
    }

    @Override
    public UUID aggregateId() {
        return hireId;
    }

    @Override
    public LocalDate effectiveDate() {
        return assignment == null ? null : assignment.startDate();
    }
}
