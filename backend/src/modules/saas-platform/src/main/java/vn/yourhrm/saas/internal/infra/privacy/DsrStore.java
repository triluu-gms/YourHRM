package vn.yourhrm.saas.internal.infra.privacy;

import static vn.yourhrm.saas.internal.infra.privacy.ConsentStore.ts;

import com.fasterxml.jackson.annotation.JsonRawValue;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import vn.yourhrm.saas.internal.infra.SaasDb;

/** Data subject requests ({@code saas.data_subject_request}) on the SaaS pool under RLS. */
@Repository
public class DsrStore {

    /** {@code fanoutStatus} and {@code evidence} are JSON text. */
    public record DsrRow(UUID id, String subjectType, UUID subjectId, String requestType, String channel,
            String purposeCode, String description, Instant receivedAt, Instant dueAt, Integer deadlineDays,
            String status, String verificationMethod, Instant verifiedAt, UUID verifiedBy, Instant decidedAt,
            UUID decidedBy, String decisionNote, @JsonRawValue String fanoutStatus, String exportObjectKey,
            String exportSha256, @JsonRawValue String evidence, UUID evidenceDocId, Instant completedAt,
            UUID completedBy, UUID createdBy, Instant updatedAt, int version) {
    }

    private static final String COLS = """
            id, subject_type, subject_id, request_type, channel, purpose_code, description, received_at, due_at,
            deadline_days, status, verification_method, verified_at, verified_by, decided_at, decided_by,
            decision_note, fanout_status::text as fanout, export_object_key, export_sha256, evidence::text as ev,
            evidence_doc_id, completed_at, completed_by, created_by, updated_at, version""";

    private static DsrRow row(ResultSet rs, int n) throws SQLException {
        return new DsrRow(rs.getObject("id", UUID.class), rs.getString("subject_type"),
                rs.getObject("subject_id", UUID.class), rs.getString("request_type"), rs.getString("channel"),
                rs.getString("purpose_code"), rs.getString("description"), ts(rs, "received_at"), ts(rs, "due_at"),
                (Integer) rs.getObject("deadline_days"), rs.getString("status"), rs.getString("verification_method"),
                ts(rs, "verified_at"), rs.getObject("verified_by", UUID.class), ts(rs, "decided_at"),
                rs.getObject("decided_by", UUID.class), rs.getString("decision_note"), rs.getString("fanout"),
                rs.getString("export_object_key"), rs.getString("export_sha256"), rs.getString("ev"),
                rs.getObject("evidence_doc_id", UUID.class), ts(rs, "completed_at"),
                rs.getObject("completed_by", UUID.class), rs.getObject("created_by", UUID.class),
                ts(rs, "updated_at"), rs.getInt("version"));
    }

    private final SaasDb db;

    public DsrStore(SaasDb db) {
        this.db = db;
    }

    public UUID insert(UUID tenant, String subjectType, UUID subjectId, String requestType, String channel,
            String purposeCode, String description, Instant receivedAt, Instant dueAt, int deadlineDays,
            long packVersion, String status, String verificationMethod, UUID verifiedBy, UUID user) {
        return db.jdbc().sql("""
                        insert into saas.data_subject_request (tenant_id, subject_type, subject_id, request_type,
                               channel, purpose_code, description, received_at, due_at, deadline_days,
                               deadline_pack_version, status, verification_method, verified_at, verified_by, created_by)
                        values (:t, :st, :s, :rt, :ch, :p, :d, :rec, :due, :days, :pv, :status, :vm,
                                case when cast(:vm as text) is null then null else now() end, :vb, :u)
                        returning id""")
                .param("t", tenant).param("st", subjectType).param("s", subjectId).param("rt", requestType)
                .param("ch", channel).param("p", purposeCode).param("d", description)
                .param("rec", Timestamp.from(receivedAt)).param("due", Timestamp.from(dueAt)).param("days", deadlineDays)
                .param("pv", packVersion).param("status", status).param("vm", verificationMethod)
                .param("vb", verifiedBy).param("u", user)
                .query(UUID.class).single();
    }

    public Optional<DsrRow> find(UUID tenant, UUID id) {
        return db.jdbc().sql("select " + COLS + " from saas.data_subject_request where tenant_id = :t and id = :id")
                .param("t", tenant).param("id", id).query(DsrStore::row).optional();
    }

    public Optional<DsrRow> findForUpdate(UUID tenant, UUID id) {
        return db.jdbc().sql("select " + COLS + " from saas.data_subject_request where tenant_id = :t and id = :id "
                        + "for update")
                .param("t", tenant).param("id", id).query(DsrStore::row).optional();
    }

    /** Open (not COMPLETED / REJECTED) requests first by due date, then the closed ones, newest first. */
    public List<DsrRow> list(UUID tenant, String status, UUID subjectId, int limit) {
        return db.jdbc().sql("select " + COLS + " from saas.data_subject_request where tenant_id = :t"
                        + (status == null ? "" : " and status = :s")
                        + (subjectId == null ? "" : " and subject_id = :sub")
                        + " order by (status in ('COMPLETED','REJECTED')), due_at, received_at desc limit :n")
                .param("t", tenant).param("s", status).param("sub", subjectId).param("n", limit)
                .query(DsrStore::row).list();
    }

    public void verify(UUID tenant, UUID id, String method, UUID user) {
        db.jdbc().sql("""
                        update saas.data_subject_request set status = 'VERIFYING', verification_method = :m,
                               verified_at = now(), verified_by = :u, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("t", tenant).param("id", id).param("m", method).param("u", user).update();
    }

    public void decide(UUID tenant, UUID id, String status, String note, UUID user, String fanout, UUID eventId) {
        db.jdbc().sql("""
                        update saas.data_subject_request set status = :s, decided_at = now(), decided_by = :u,
                               decision_note = :note, fanout_status = cast(:f as jsonb), opened_event_id = :e,
                               version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("t", tenant).param("id", id).param("s", status).param("note", note).param("u", user)
                .param("f", fanout).param("e", eventId).update();
    }

    /** Sets one module's entry of {@code fanout_status}; moves APPROVED to IN_PROGRESS. */
    public void fanout(UUID tenant, UUID id, String module, String entryJson) {
        db.jdbc().sql("""
                        update saas.data_subject_request
                           set fanout_status = jsonb_set(fanout_status, array[cast(:m as text)], cast(:e as jsonb), true),
                               status = case when status = 'APPROVED' then 'IN_PROGRESS' else status end,
                               version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("t", tenant).param("id", id).param("m", module).param("e", entryJson).update();
    }

    public void exportArchive(UUID tenant, UUID id, String objectKey, String sha256) {
        db.jdbc().sql("""
                        update saas.data_subject_request set export_object_key = :k, export_sha256 = :h,
                               version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("t", tenant).param("id", id).param("k", objectKey).param("h", sha256).update();
    }

    public void complete(UUID tenant, UUID id, String evidenceJson, UUID evidenceDocId, UUID user) {
        db.jdbc().sql("""
                        update saas.data_subject_request set status = 'COMPLETED', completed_at = now(),
                               completed_by = :u, evidence = cast(:ev as jsonb), evidence_doc_id = :doc,
                               version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("t", tenant).param("id", id).param("ev", evidenceJson).param("doc", evidenceDocId)
                .param("u", user).update();
    }
}
