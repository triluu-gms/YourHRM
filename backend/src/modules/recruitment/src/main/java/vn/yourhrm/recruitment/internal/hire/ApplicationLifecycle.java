package vn.yourhrm.recruitment.internal.hire;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.recruitment.internal.infra.RecDb;
import vn.yourhrm.recruitment.internal.pipeline.ApplicationStages;
import vn.yourhrm.recruitment.internal.requisition.RequisitionVacancies;
import vn.yourhrm.recruitment.internal.requisition.RequisitionVacancies.Counters;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * What the hiring slice needs from the other parts of the module: reads of the application, candidate and accepted
 * offer, the application's moves through the pipeline ({@link ApplicationStages}: stage, status and stage history)
 * and the requisition's vacancy counters ({@link RequisitionVacancies}: FILLED publishes
 * {@code rec.RequisitionStatusChanged}, so openings and postings come down). Repeated events are no-ops. Must be
 * called inside a Recruitment transaction.
 */
@Component
public class ApplicationLifecycle {

    /** The application with what the hiring slice needs from the candidate, opening and requisition. */
    public record ApplicationFacts(UUID applicationId, UUID candidateId, UUID jobOpeningId, UUID requisitionId,
            UUID legalEntityId, UUID orgUnitId, String status, String preboardingStatus, boolean internal,
            UUID internalEmploymentId, UUID referralId, String sourceChannel, Instant appliedAt) {
    }

    /** The accepted offer version of an application (Dev3's rec.offer). */
    public record AcceptedOffer(UUID offerId, int offerVersion, UUID legalEntityId, UUID orgUnitId, UUID positionId,
            UUID jobTitleId, UUID gradeId, String jobLevelCode, UUID workLocationId, UUID managerEmploymentId,
            String employmentType, java.math.BigDecimal fte, LocalDate startDate, String contractTypeCode,
            Integer contractTermMonths, Integer probationDays, java.math.BigDecimal probationPct, String salaryBasis,
            java.math.BigDecimal baseSalaryAmount, java.math.BigDecimal agreedNetAmount, String currencyCode,
            String allowancesJson, String bonusTermsJson, boolean outOfBand, UUID simLegalPackId,
            Integer simOverrideVersion, boolean workPermitRequired, UUID signedDocumentId,
            UUID offerLetterDocumentId, String postProbationContractTypeCode, Integer postProbationTermMonths) {
    }

    private final RecDb db;
    private final ApplicationStages stages;
    private final RequisitionVacancies vacancies;

    public ApplicationLifecycle(RecDb db, ApplicationStages stages, RequisitionVacancies vacancies) {
        this.db = db;
        this.stages = stages;
        this.vacancies = vacancies;
    }

    public Optional<ApplicationFacts> facts(UUID applicationId) {
        return db.jdbc().sql("""
                        select a.id, a.candidate_id, a.job_opening_id, o.requisition_id, r.legal_entity_id,
                               r.org_unit_id, a.status, a.preboarding_status, a.is_internal, a.internal_employment_id,
                               a.referral_id, a.source_channel, a.applied_at
                          from rec.application a
                          join rec.job_opening o on o.tenant_id = a.tenant_id and o.id = a.job_opening_id
                          join rec.requisition r on r.tenant_id = o.tenant_id and r.id = o.requisition_id
                         where a.tenant_id = :t and a.id = :id""")
                .param("t", tenant()).param("id", applicationId)
                .query((rs, n) -> new ApplicationFacts(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getObject(4, UUID.class), rs.getObject(5, UUID.class),
                        rs.getObject(6, UUID.class), rs.getString(7), rs.getString(8), rs.getBoolean(9),
                        rs.getObject(10, UUID.class), rs.getObject(11, UUID.class), rs.getString(12),
                        rs.getObject(13, java.time.OffsetDateTime.class).toInstant()))
                .optional();
    }

    public Optional<AcceptedOffer> acceptedOffer(UUID applicationId) {
        return db.jdbc().sql("""
                        select id, offer_version, legal_entity_id, org_unit_id, position_id, job_title_id, grade_id,
                               job_level_code, work_location_id, manager_employment_id, employment_type, fte,
                               start_date, contract_type_code, contract_term_months, probation_days, probation_pct,
                               salary_basis, base_salary_amount, agreed_net_amount, currency_code,
                               allowances::text, bonus_terms::text, is_out_of_band, sim_legal_pack_id,
                               sim_override_version, is_work_permit_required, signed_document_id,
                               offer_letter_document_id, post_probation_contract_type_code,
                               post_probation_term_months
                          from rec.offer
                         where tenant_id = :t and application_id = :a and status = 'ACCEPTED'""")
                .param("t", tenant()).param("a", applicationId)
                .query((rs, n) -> new AcceptedOffer(rs.getObject(1, UUID.class), rs.getInt(2),
                        rs.getObject(3, UUID.class), rs.getObject(4, UUID.class), rs.getObject(5, UUID.class),
                        rs.getObject(6, UUID.class), rs.getObject(7, UUID.class), rs.getString(8),
                        rs.getObject(9, UUID.class), rs.getObject(10, UUID.class), rs.getString(11),
                        rs.getBigDecimal(12), rs.getObject(13, LocalDate.class), rs.getString(14),
                        (Integer) rs.getObject(15), (Integer) rs.getObject(16), rs.getBigDecimal(17),
                        rs.getString(18), rs.getBigDecimal(19), rs.getBigDecimal(20), rs.getString(21),
                        rs.getString(22), rs.getString(23), rs.getBoolean(24), rs.getObject(25, UUID.class),
                        (Integer) rs.getObject(26), rs.getBoolean(27), rs.getObject(28, UUID.class),
                        rs.getObject(29, UUID.class), rs.getString(30), rs.getObject(31, Integer.class)))
                .optional();
    }

    public void setPreboardingStatus(UUID applicationId, String preboardingStatus) {
        db.jdbc().sql("update rec.application set preboarding_status = :s, updated_by = :u "
                        + "where tenant_id = :t and id = :id and preboarding_status <> :s")
                .param("s", preboardingStatus).param("u", user()).param("t", tenant()).param("id", applicationId)
                .update();
    }

    /**
     * Moves the application to {@code toStatus} through the pipeline: READY_TO_HIRE (pre-boarding ready), OFFERED
     * (pre-boarding reopened), HIRED (People accepted) or WITHDRAWN (hire withdrawn / no-show). False when the
     * application already has that status.
     */
    public boolean moveTo(UUID applicationId, String toStatus, String reasonCode) {
        String from = db.jdbc().sql("select status from rec.application where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", applicationId).query(String.class).optional().orElse(null);
        if (from == null || from.equals(toStatus)) {
            return false;
        }
        UUID actor = user();
        switch (toStatus) {
            case "READY_TO_HIRE" -> stages.markReadyToHire(applicationId, actor);
            case "OFFERED" -> stages.reopen(applicationId, "PREBOARDING", reasonCode, actor);
            case "HIRED" -> stages.markHired(applicationId, Instant.now(), actor);
            case "WITHDRAWN" -> stages.withdrawHire(applicationId, reasonCode, actor);
            default -> throw new IllegalArgumentException("The hiring slice does not move applications to " + toStatus);
        }
        return true;
    }

    /** People accepted the hire: one more filled vacancy, one reservation less (BR-REC-047/050). */
    public void requisitionFilled(UUID requisitionId) {
        Counters c = vacancies.counters(requisitionId);
        if (c.filled() < c.vacancies()) {
            vacancies.fill(requisitionId);
        }
    }

    /** The reservation of an accepted offer is released (withdrawn before People accepted the hire). */
    public void requisitionReservationReleased(UUID requisitionId) {
        if (vacancies.counters(requisitionId).reserved() > 0) {
            vacancies.releaseReservation(requisitionId);
        }
    }

    /** Dev2's candidate row: what the hand-off needs (non-P3 plaintext + the P3 ciphertexts). */
    public record CandidateFacts(UUID id, String familyName, String middleName, String givenName, String fullName,
            LocalDate birthDate, String genderCode, String nationalityCode, UUID employeePersonId,
            UUID employeeEmploymentId, String status, int subjectKeyVersion, byte[] emailEnc, byte[] phoneEnc,
            byte[] addressEnc, String idDocType, byte[] idDocEnc) {
    }

    public Optional<CandidateFacts> candidate(UUID candidateId) {
        return db.jdbc().sql("""
                        select id, family_name, middle_name, given_name, full_name, birth_date, gender_code,
                               nationality_code, employee_person_id, employee_employment_id, status,
                               subject_key_version, email_enc, phone_enc, address_enc, id_doc_type, id_doc_enc
                          from rec.candidate where tenant_id = :t and id = :id""")
                .param("t", tenant()).param("id", candidateId)
                .query((rs, n) -> new CandidateFacts(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getObject(6, LocalDate.class), rs.getString(7),
                        rs.getString(8), rs.getObject(9, UUID.class), rs.getObject(10, UUID.class), rs.getString(11),
                        rs.getInt(12), rs.getBytes(13), rs.getBytes(14), rs.getBytes(15), rs.getString(16),
                        rs.getBytes(17)))
                .optional();
    }

    /** A hire accepted by People was cancelled (no-show) or withdrawn: the vacancy reopens (BR-REC-052). */
    public void requisitionReopened(UUID requisitionId) {
        if (vacancies.counters(requisitionId).filled() > 0) {
            vacancies.reopen(requisitionId);
        }
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID user() {
        return TenantContext.current().userAccountId();
    }
}
