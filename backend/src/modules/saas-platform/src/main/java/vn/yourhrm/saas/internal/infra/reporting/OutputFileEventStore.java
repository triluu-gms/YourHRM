package vn.yourhrm.saas.internal.infra.reporting;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/** The output file centre history {@code saas.output_file_event} (append-only, tenant RLS). */
@Repository
public class OutputFileEventStore {

    public record EventRow(UUID id, String module, String fileKind, UUID fileId, UUID legalEntityId, String action,
            String fileName, String contentSha256, Long sizeBytes, String templateVersion, String uploadTarget,
            LocalDate uploadedOn, String reference, boolean stepUp, UUID actorId, Instant occurredAt) {
    }

    public record NewEvent(String module, String fileKind, UUID fileId, UUID legalEntityId, String action,
            String fileName, String contentSha256, Long sizeBytes, String templateVersion, String uploadTarget,
            LocalDate uploadedOn, String reference, String stepUpRef) {
    }

    private final SaasDb db;

    public OutputFileEventStore(SaasDb db) {
        this.db = db;
    }

    public UUID insert(NewEvent e) {
        TenantContext ctx = TenantContext.current();
        return db.jdbc().sql("""
                        insert into saas.output_file_event (tenant_id, module, file_kind, file_id, legal_entity_id,
                               action, file_name, content_sha256, size_bytes, template_version, upload_target,
                               uploaded_on, reference, step_up_ref, actor_id)
                        values (:t, :m, :k, :f, :le, :a, :fn, :sha, :size, :tv, :ut, :uo, :ref, :su, :actor)
                        returning id""")
                .param("t", ctx.tenantId()).param("m", e.module()).param("k", e.fileKind()).param("f", e.fileId())
                .param("le", e.legalEntityId()).param("a", e.action()).param("fn", e.fileName())
                .param("sha", e.contentSha256()).param("size", e.sizeBytes()).param("tv", e.templateVersion())
                .param("ut", e.uploadTarget()).param("uo", e.uploadedOn()).param("ref", e.reference())
                .param("su", e.stepUpRef()).param("actor", ctx.userAccountId())
                .query(UUID.class).single();
    }

    /** Events of the given files, oldest first. */
    public List<EventRow> events(Collection<UUID> fileIds) {
        if (fileIds.isEmpty()) {
            return List.of();
        }
        return db.jdbc().sql("""
                        select id, module, file_kind, file_id, legal_entity_id, action, file_name, content_sha256,
                               size_bytes, template_version, upload_target, uploaded_on, reference,
                               step_up_ref is not null as step_up, actor_id, occurred_at
                          from saas.output_file_event where file_id in (:ids) order by occurred_at, id""")
                .param("ids", List.copyOf(fileIds))
                .query((rs, n) -> new EventRow(rs.getObject("id", UUID.class), rs.getString("module"),
                        rs.getString("file_kind"), rs.getObject("file_id", UUID.class),
                        rs.getObject("legal_entity_id", UUID.class), rs.getString("action"), rs.getString("file_name"),
                        rs.getString("content_sha256"), (Long) rs.getObject("size_bytes"),
                        rs.getString("template_version"), rs.getString("upload_target"),
                        rs.getObject("uploaded_on", LocalDate.class), rs.getString("reference"),
                        rs.getBoolean("step_up"), rs.getObject("actor_id", UUID.class),
                        ts(rs.getTimestamp("occurred_at"))))
                .list();
    }

    private static Instant ts(Timestamp t) {
        return t == null ? null : t.toInstant();
    }
}
