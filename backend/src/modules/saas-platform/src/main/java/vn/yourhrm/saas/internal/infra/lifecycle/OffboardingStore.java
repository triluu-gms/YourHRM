package vn.yourhrm.saas.internal.infra.lifecycle;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.saas.internal.infra.lifecycle.LifecycleStore.ExportRow;
import vn.yourhrm.saas.internal.infra.lifecycle.LifecycleStore.Hold;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * The bound tenant's side of the data lifecycle ({@code yhrm_app_saas} under RLS): its full exports, its legal holds and
 * its own tenant row (owner, state, purge date).
 */
@Repository
public class OffboardingStore {

    /** The tenant row as its users may see it. */
    public record OwnTenant(UUID id, String slug, String state, UUID ownerIdentityId, Instant purgeDueAt,
            Instant purgedAt) {
    }

    private final SaasDb db;

    public OffboardingStore(SaasDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    public Optional<OwnTenant> ownTenant() {
        return db.jdbc().sql("""
                        select id, slug, state, owner_identity_id, purge_due_at, purged_at from saas.tenant
                         where id = :t""")
                .param("t", tenant())
                .query((rs, n) -> new OwnTenant(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getObject(4, UUID.class), LifecycleStore.instant(rs, 5), LifecycleStore.instant(rs, 6)))
                .optional();
    }

    public List<ExportRow> exports() {
        return db.jdbc().sql("select " + LifecycleStore.EXPORT_COLS
                        + " from saas.tenant_export where tenant_id = :t order by requested_at desc limit 50")
                .param("t", tenant()).query(LifecycleStore::export).list();
    }

    public Optional<ExportRow> export(UUID id) {
        return db.jdbc().sql("select " + LifecycleStore.EXPORT_COLS
                        + " from saas.tenant_export where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", id).query(LifecycleStore::export).optional();
    }

    public Optional<ExportRow> openExport() {
        return db.jdbc().sql("select " + LifecycleStore.EXPORT_COLS + """
                         from saas.tenant_export where tenant_id = :t and status in ('REQUESTED', 'RUNNING')
                         order by requested_at limit 1""")
                .param("t", tenant()).query(LifecycleStore::export).optional();
    }

    public UUID insertExport(String trigger, UUID user, String reason, Instant dueAt) {
        return db.jdbc().sql("""
                        insert into saas.tenant_export (tenant_id, trigger_type, requested_by_user, reason, due_at)
                        values (:t, :trigger, :user, :reason, :due) returning id""")
                .param("t", tenant()).param("trigger", trigger).param("user", user).param("reason", reason)
                .param("due", Timestamp.from(dueAt)).query(UUID.class).single();
    }

    /** The sealed passphrase of a READY, unexpired export ({@link ExportSecretCipher}), or null. */
    public byte[] passphrase(UUID id) {
        return db.jdbc().sql("""
                        select passphrase_enc from saas.tenant_export
                         where tenant_id = :t and id = :id and status = 'READY' and expires_at > now()""")
                .param("t", tenant()).param("id", id).query((rs, n) -> rs.getBytes(1)).optional().orElse(null);
    }

    public void countDownload(UUID id) {
        db.jdbc().sql("""
                        update saas.tenant_export set download_count = download_count + 1, last_downloaded_at = now()
                         where tenant_id = :t and id = :id""")
                .param("t", tenant()).param("id", id).update();
    }

    // ============================================================================================ legal holds

    public List<Hold> holds(boolean activeOnly) {
        return db.jdbc().sql("select " + LifecycleStore.HOLD_COLS + """
                         from saas.legal_hold where tenant_id = :t and (not :a or released_at is null)
                         order by placed_at desc""")
                .param("t", tenant()).param("a", activeOnly).query(LifecycleStore::hold).list();
    }

    public UUID insertHold(String scope, String category, String subjectType, UUID subjectId, String reason,
            String reference, UUID by) {
        return db.jdbc().sql("""
                        insert into saas.legal_hold (tenant_id, scope, data_category, subject_type, subject_id, reason,
                               reference, placed_by_type, placed_by)
                        values (:t, :scope, :cat, :st, :sid, :r, :ref, 'USER', :by) returning id""")
                .param("t", tenant()).param("scope", scope).param("cat", category).param("st", subjectType)
                .param("sid", subjectId).param("r", reason).param("ref", reference).param("by", by)
                .query(UUID.class).single();
    }

    /** Releases a CATEGORY / SUBJECT hold; TENANT holds are the operator's. */
    public int releaseHold(UUID id, UUID by, String reason) {
        return db.jdbc().sql("""
                        update saas.legal_hold set released_at = now(), released_by = :by, release_reason = :r
                         where tenant_id = :t and id = :id and released_at is null and scope <> 'TENANT'""")
                .param("by", by).param("r", reason).param("t", tenant()).param("id", id).update();
    }
}
