package vn.yourhrm.recruitment.internal.hire;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.recruitment.internal.infra.RecDb;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Reads and status changes of rows owned by the other phase-2 slices that the hiring slice needs: the application
 * (Dev2: status READY_TO_HIRE / HIRED / back to OFFERED, pre-boarding status, stage history), the accepted offer
 * (Dev3, read only) and the requisition counters (Dev1: filled / reserved).
 *
 * <p>REC-INTEGRATE: replace with the pipeline API of Dev2 (application status + stage history), the offer API of Dev3
 * and the requisition API of Dev1 when the slices are merged. Must be called inside a Recruitment transaction.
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
            UUID offerLetterDocumentId) {
    }

    private final RecDb db;

    public ApplicationLifecycle(RecDb db) {
        this.db = db;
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
                               offer_letter_document_id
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
                        rs.getObject(29, UUID.class)))
                .optional();
    }

    public void setPreboardingStatus(UUID applicationId, String preboardingStatus) {
        db.jdbc().sql("update rec.application set preboarding_status = :s, updated_by = :u "
                        + "where tenant_id = :t and id = :id and preboarding_status <> :s")
                .param("s", preboardingStatus).param("u", user()).param("t", tenant()).param("id", applicationId)
                .update();
    }

    /**
     * Moves the application to {@code toStatus} and appends the stage-history row (BR-REC-031, no free text). HIRED
     * sets {@code hired_at}; leaving HIRED clears it. No change when the status is already {@code toStatus}.
     */
    public boolean moveTo(UUID applicationId, String toStatus, String reasonCode) {
        String from = db.jdbc().sql("select status from rec.application where tenant_id = :t and id = :id for update")
                .param("t", tenant()).param("id", applicationId).query(String.class).optional().orElse(null);
        if (from == null || from.equals(toStatus)) {
            return false;
        }
        db.jdbc().sql("""
                        update rec.application
                           set status = :s,
                               hired_at = case when :s = 'HIRED' then now() else null end,
                               withdrawal_reason_code = case when :s = 'WITHDRAWN' then cast(:r as text)
                                                             else withdrawal_reason_code end,
                               closed_at = case when :s in ('WITHDRAWN','CLOSED') then now() else closed_at end,
                               updated_by = :u
                         where tenant_id = :t and id = :id""")
                .param("s", toStatus).param("r", reasonCode).param("u", user()).param("t", tenant())
                .param("id", applicationId).update();
        db.jdbc().sql("""
                        insert into rec.stage_history (tenant_id, application_id, from_status, to_status, reason_code,
                               changed_by, created_by)
                        values (:t, :a, :f, :s, :r, :u, :u)""")
                .param("t", tenant()).param("a", applicationId).param("f", from).param("s", toStatus)
                .param("r", reasonCode).param("u", user()).update();
        return true;
    }

    /** People accepted the hire: one more filled vacancy, one reservation less (BR-REC-047/050). */
    public void requisitionFilled(UUID requisitionId) {
        db.jdbc().sql("""
                        update rec.requisition
                           set filled_count = filled_count + 1,
                               reserved_count = greatest(reserved_count - 1, 0),
                               status = case when filled_count + 1 >= vacancies and status = 'APPROVED' then 'FILLED'
                                             else status end
                         where tenant_id = :t and id = :id and filled_count < vacancies""")
                .param("t", tenant()).param("id", requisitionId).update();
    }

    /** The reservation of an accepted offer is released (renege before People accepted the hire). */
    public void requisitionReservationReleased(UUID requisitionId) {
        db.jdbc().sql("update rec.requisition set reserved_count = greatest(reserved_count - 1, 0) "
                        + "where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", requisitionId).update();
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
        db.jdbc().sql("""
                        update rec.requisition
                           set filled_count = greatest(filled_count - 1, 0),
                               status = case when status = 'FILLED' then 'APPROVED' else status end
                         where tenant_id = :t and id = :id""")
                .param("t", tenant()).param("id", requisitionId).update();
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID user() {
        return TenantContext.current().userAccountId();
    }
}
