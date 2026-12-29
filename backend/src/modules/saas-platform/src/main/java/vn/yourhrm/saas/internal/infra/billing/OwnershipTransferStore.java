package vn.yourhrm.saas.internal.infra.billing;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.shared.common.id.Ids;

/** {@code saas.ownership_transfer} (BR-SAAS-020). */
@Repository
public class OwnershipTransferStore {

    public record Transfer(UUID tenantId, UUID id, String path, String status, UUID fromUserId, UUID fromIdentityId,
            UUID toUserId, UUID toIdentityId, String reason, String evidenceRef, UUID requestedByUser,
            UUID requestedByOperator, UUID decidedByOperator, String decisionNote, Instant expiresAt,
            Instant createdAt, Instant decidedAt, Instant completedAt) {
    }

    private static final String COLS = """
            tenant_id, id, path, status, from_user_id, from_identity_id, to_user_id, to_identity_id, reason,
            evidence_ref, requested_by_user, requested_by_operator, decided_by_operator, decision_note, expires_at,
            created_at, decided_at, completed_at
              from saas.ownership_transfer""";

    private final PlatformDb db;
    private final SaasDb saas;

    public OwnershipTransferStore(PlatformDb db, SaasDb saas) {
        this.db = db;
        this.saas = saas;
    }

    public UUID insert(UUID tenantId, String path, String status, UUID fromUser, UUID fromIdentity, UUID toUser,
            UUID toIdentity, String reason, String evidenceRef, UUID byUser, UUID byOperator, String stepUp,
            Instant expiresAt) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into saas.ownership_transfer (tenant_id, id, path, status, from_user_id, from_identity_id,
                               to_user_id, to_identity_id, reason, evidence_ref, requested_by_user,
                               requested_by_operator, step_up_evidence, expires_at)
                        values (:t, :id, :path, :s, :fu, :fi, :tu, :ti, :r, :ev, :bu, :bo, :su, :x)""")
                .param("t", tenantId).param("id", id).param("path", path).param("s", status).param("fu", fromUser)
                .param("fi", fromIdentity).param("tu", toUser).param("ti", toIdentity).param("r", reason)
                .param("ev", evidenceRef).param("bu", byUser).param("bo", byOperator).param("su", stepUp)
                .param("x", Timestamp.from(expiresAt)).update();
        return id;
    }

    public Optional<Transfer> lock(UUID tenantId, UUID id) {
        return db.jdbc().sql("select " + COLS + " where tenant_id = :t and id = :id for update")
                .param("t", tenantId).param("id", id).query(OwnershipTransferStore::row).optional();
    }

    public Optional<Transfer> get(UUID tenantId, UUID id) {
        return db.jdbc().sql("select " + COLS + " where tenant_id = :t and id = :id")
                .param("t", tenantId).param("id", id).query(OwnershipTransferStore::row).optional();
    }

    public Optional<Transfer> open(UUID tenantId) {
        return db.jdbc().sql("select " + COLS + " where tenant_id = :t and status in ('PENDING_ACCEPTANCE', "
                + "'PENDING_APPROVAL')").param("t", tenantId).query(OwnershipTransferStore::row).optional();
    }

    public List<Transfer> list(UUID tenantId) {
        return db.jdbc().sql("select " + COLS + " where cast(:t as uuid) is null or tenant_id = :t "
                + "order by created_at desc limit 200").param("t", tenantId).query(OwnershipTransferStore::row).list();
    }

    /** The bound tenant's transfers (tenant pool, RLS). */
    public List<Transfer> own() {
        return saas.jdbc().sql("select " + COLS + " order by created_at desc limit 50")
                .query(OwnershipTransferStore::row).list();
    }

    public void decide(UUID tenantId, UUID id, String status, UUID operator, String note, boolean completed,
            String stepUp) {
        db.jdbc().sql("""
                        update saas.ownership_transfer
                           set status = :s, decided_by_operator = coalesce(cast(:op as uuid), decided_by_operator),
                               decision_note = coalesce(cast(:n as text), decision_note), decided_at = now(),
                               completed_at = case when cast(:c as boolean) then now() else completed_at end,
                               step_up_evidence = case when cast(:su as text) is null then step_up_evidence
                                                       else coalesce(step_up_evidence || ' | ', '') || cast(:su as text) end
                         where tenant_id = :t and id = :id""")
                .param("s", status).param("op", operator).param("n", note).param("c", completed).param("su", stepUp)
                .param("t", tenantId).param("id", id).update();
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }

    private static Transfer row(ResultSet rs, int n) throws SQLException {
        return new Transfer(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                rs.getString(4), rs.getObject(5, UUID.class), rs.getObject(6, UUID.class), rs.getObject(7, UUID.class),
                rs.getObject(8, UUID.class), rs.getString(9), rs.getString(10), rs.getObject(11, UUID.class),
                rs.getObject(12, UUID.class), rs.getObject(13, UUID.class), rs.getString(14),
                instant(rs.getTimestamp(15)), instant(rs.getTimestamp(16)), instant(rs.getTimestamp(17)),
                instant(rs.getTimestamp(18)));
    }
}
