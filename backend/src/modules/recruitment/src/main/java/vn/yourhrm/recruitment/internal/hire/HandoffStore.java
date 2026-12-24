package vn.yourhrm.recruitment.internal.hire;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.recruitment.internal.infra.RecDb;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/** SQL of {@code rec.hire_handoff} (BR-REC-050..054, NFR-REC-005). Inside a Recruitment transaction. */
@Component
public class HandoffStore {

    /** A hand-off row joined with the names the dashboard shows (candidate full name is P1). */
    public record Handoff(UUID id, String handoffType, UUID candidateId, String candidateName, UUID applicationId,
            UUID offerId, int offerVersion, UUID requisitionId, String requisitionCode, UUID legalEntityId,
            UUID orgUnitId, UUID matchedPersonId, String lastEventType, UUID lastOutboxEventId, int amendSeq,
            int resendCount, Instant sentAt, String peopleStatus, Instant peopleStatusAt, String peopleErrorCode,
            String peopleErrorMessage, UUID personId, UUID employmentId, UUID assignmentId, UUID contractId,
            boolean workPermitRequired, String workPermitStatusCode, String hrOverrideReason, LocalDate startDate,
            LocalDate startedOn, Instant createdAt, int version) {
    }

    private static final String SELECT = """
            select h.id, h.handoff_type, h.candidate_id, c.full_name, h.application_id, h.offer_id, h.offer_version,
                   h.requisition_id, r.code, h.legal_entity_id, h.org_unit_id, h.matched_person_id, h.last_event_type,
                   h.last_outbox_event_id, h.amend_seq, h.resend_count, h.sent_at, h.people_status,
                   h.people_status_at, h.people_error_code, h.people_error_message, h.person_id, h.employment_id,
                   h.assignment_id, h.contract_id, h.is_work_permit_required, h.work_permit_status_code,
                   h.hr_override_reason, h.start_date, h.started_on, h.created_at, h.version
              from rec.hire_handoff h
              join rec.candidate c on c.tenant_id = h.tenant_id and c.id = h.candidate_id
              join rec.requisition r on r.tenant_id = h.tenant_id and r.id = h.requisition_id
            """;

    private final RecDb db;

    public HandoffStore(RecDb db) {
        this.db = db;
    }

    public Optional<Handoff> get(UUID hireId) {
        return db.jdbc().sql(SELECT + " where h.tenant_id = :t and h.id = :id").param("t", tenant())
                .param("id", hireId).query(HandoffStore::map).optional();
    }

    /** The live (PENDING / ACCEPTED) hand-off of an application. */
    public Optional<Handoff> liveOfApplication(UUID applicationId) {
        return db.jdbc().sql(SELECT + " where h.tenant_id = :t and h.application_id = :a "
                        + "and h.people_status in ('PENDING','ACCEPTED')")
                .param("t", tenant()).param("a", applicationId).query(HandoffStore::map).optional();
    }

    /** The live hand-off People knows under {@code employmentId}. */
    public Optional<Handoff> liveOfEmployment(UUID employmentId) {
        return db.jdbc().sql(SELECT + " where h.tenant_id = :t and h.employment_id = :e "
                        + "and h.people_status in ('PENDING','ACCEPTED') order by h.created_at desc limit 1")
                .param("t", tenant()).param("e", employmentId).query(HandoffStore::map).optional();
    }

    /** Dashboard rows with one of {@code statuses} (all when empty), oldest first. */
    public List<Handoff> list(List<String> statuses, int limit) {
        return db.jdbc().sql(SELECT + " where h.tenant_id = :t and (cardinality(cast(:s as text[])) = 0 "
                        + "or h.people_status = any(cast(:s as text[]))) order by h.created_at limit :n")
                .param("t", tenant()).param("s", statuses.toArray(String[]::new))
                .param("n", Math.min(Math.max(limit, 1), 500)).query(HandoffStore::map).list();
    }

    public void insert(UUID hireId, String type, ApplicationLifecycle.ApplicationFacts a,
            ApplicationLifecycle.AcceptedOffer o, UUID matchedPersonId, boolean permitRequired, String permitStatus,
            String overrideReason, String eventType) {
        db.jdbc().sql("""
                        insert into rec.hire_handoff (tenant_id, id, handoff_type, candidate_id, application_id,
                               offer_id, offer_version, requisition_id, matched_person_id, last_event_type,
                               is_work_permit_required, work_permit_status_code, hr_override_reason, legal_entity_id,
                               org_unit_id, start_date, created_by, updated_by)
                        values (:t, :id, :ty, :c, :a, :o, :ov, :r, :mp, :ev, :wp, :wps, :hr, :le, :ou, :sd, :u, :u)""")
                .param("t", tenant()).param("id", hireId).param("ty", type).param("c", a.candidateId())
                .param("a", a.applicationId()).param("o", o.offerId()).param("ov", o.offerVersion())
                .param("r", a.requisitionId()).param("mp", matchedPersonId).param("ev", eventType)
                .param("wp", permitRequired).param("wps", permitStatus).param("hr", overrideReason)
                .param("le", o.legalEntityId()).param("ou", a.orgUnitId()).param("sd", o.startDate())
                .param("u", user()).update();
    }

    /** Records the event just written to the outbox for the hand-off. */
    public void sent(UUID hireId, String eventType, UUID outboxEventId, String payloadSha256) {
        db.jdbc().sql("""
                        update rec.hire_handoff set last_event_type = :ev, last_outbox_event_id = :o,
                               payload_sha256 = :h, sent_at = now(), updated_by = :u
                         where tenant_id = :t and id = :id""")
                .param("ev", eventType).param("o", outboxEventId).param("h", payloadSha256).param("u", user())
                .param("t", tenant()).param("id", hireId).update();
    }

    public void resent(UUID hireId) {
        db.jdbc().sql("""
                        update rec.hire_handoff set resend_count = resend_count + 1, people_status = 'PENDING',
                               people_status_at = now(), people_error_code = null, people_error_message = null,
                               updated_by = :u
                         where tenant_id = :t and id = :id""")
                .param("u", user()).param("t", tenant()).param("id", hireId).update();
    }

    public void amended(UUID hireId, UUID offerId, int offerVersion, LocalDate startDate) {
        db.jdbc().sql("""
                        update rec.hire_handoff set amend_seq = amend_seq + 1, offer_id = :o, offer_version = :ov,
                               start_date = :sd, updated_by = :u
                         where tenant_id = :t and id = :id""")
                .param("o", offerId).param("ov", offerVersion).param("sd", startDate).param("u", user())
                .param("t", tenant()).param("id", hireId).update();
    }

    public void status(UUID hireId, String status, String errorCode, String errorMessage) {
        db.jdbc().sql("""
                        update rec.hire_handoff set people_status = :s, people_status_at = now(),
                               people_error_code = :ec, people_error_message = :em, updated_by = :u
                         where tenant_id = :t and id = :id""")
                .param("s", status).param("ec", errorCode).param("em", errorMessage).param("u", user())
                .param("t", tenant()).param("id", hireId).update();
    }

    public void accepted(UUID hireId, UUID personId, UUID employmentId, UUID assignmentId, UUID contractId) {
        db.jdbc().sql("""
                        update rec.hire_handoff set people_status = 'ACCEPTED', people_status_at = now(),
                               people_error_code = null, people_error_message = null, person_id = :p,
                               employment_id = :e, assignment_id = :as, contract_id = :c, updated_by = :u
                         where tenant_id = :t and id = :id""")
                .param("p", personId).param("e", employmentId).param("as", assignmentId).param("c", contractId)
                .param("u", user()).param("t", tenant()).param("id", hireId).update();
    }

    public void startDate(UUID hireId, LocalDate startDate) {
        db.jdbc().sql("update rec.hire_handoff set start_date = :d, updated_by = :u where tenant_id = :t and id = :id")
                .param("d", startDate).param("u", user()).param("t", tenant()).param("id", hireId).update();
    }

    public void startedOn(UUID hireId, LocalDate startedOn) {
        db.jdbc().sql("update rec.hire_handoff set started_on = :d, updated_by = :u where tenant_id = :t and id = :id")
                .param("d", startedOn).param("u", user()).param("t", tenant()).param("id", hireId).update();
    }

    /** People's probation result of the hire (R-13 quality of hire). */
    public void probation(UUID hireId, String result, LocalDate on) {
        db.jdbc().sql("""
                        update rec.hire_handoff set probation_result = :r, probation_result_on = :d, updated_by = :u
                         where tenant_id = :t and id = :id""")
                .param("r", result).param("d", on).param("u", user()).param("t", tenant()).param("id", hireId)
                .update();
    }

    /** The hired employee left (R-13 retention). */
    public void terminatedOn(UUID hireId, LocalDate on) {
        db.jdbc().sql("update rec.hire_handoff set terminated_on = :d, updated_by = :u where tenant_id = :t and id = :id")
                .param("d", on).param("u", user()).param("t", tenant()).param("id", hireId).update();
    }

    private static Handoff map(ResultSet rs, int n) throws SQLException {
        return new Handoff(rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, UUID.class), rs.getString(4),
                rs.getObject(5, UUID.class), rs.getObject(6, UUID.class), rs.getInt(7), rs.getObject(8, UUID.class),
                rs.getString(9), rs.getObject(10, UUID.class), rs.getObject(11, UUID.class),
                rs.getObject(12, UUID.class), rs.getString(13), rs.getObject(14, UUID.class), rs.getInt(15),
                rs.getInt(16), instant(rs, 17), rs.getString(18), instant(rs, 19), rs.getString(20), rs.getString(21),
                rs.getObject(22, UUID.class), rs.getObject(23, UUID.class), rs.getObject(24, UUID.class),
                rs.getObject(25, UUID.class), rs.getBoolean(26), rs.getString(27), rs.getString(28),
                rs.getObject(29, LocalDate.class), rs.getObject(30, LocalDate.class), instant(rs, 31), rs.getInt(32));
    }

    private static Instant instant(ResultSet rs, int i) throws SQLException {
        java.sql.Timestamp t = rs.getTimestamp(i);
        return t == null ? null : t.toInstant();
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID user() {
        return TenantContext.current().userAccountId();
    }
}
