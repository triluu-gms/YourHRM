package vn.yourhrm.saas.internal.infra.support;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.shared.common.id.Ids;

/**
 * Break-glass requests ({@code saas.break_glass_request}, platform) and the per-tenant access rows
 * ({@code saas.break_glass_access}): operators write on {@link PlatformDb}; Core's grant check reads the access row on
 * {@link SaasDb} in the token's tenant context (RLS), so a request never opens a tenant it does not name (BR-SAAS-036).
 */
@Repository
public class BreakGlassStore {

    public record RequestRow(UUID id, String incidentRef, String reason, List<UUID> tenantIds, String accessMode,
            boolean includesSensitive, int requestedHours, UUID requestedBy, String requestedByDisplay, String status,
            UUID decidedBy, String decidedByDisplay, Instant decidedAt, String decisionNote, Instant validFrom,
            Instant validTo, Instant endedAt, UUID endedBy, String endReason, Instant createdAt,
            boolean requesterSecurityOfficer, boolean securityReviewRequired, Instant securityReviewDueAt,
            Instant reviewedAt, UUID reviewedBy, String reviewedByDisplay, String reviewNote) {
    }

    public record AccessRow(UUID tenantId, UUID id, UUID requestId, UUID operatorId, String operatorDisplay,
            UUID approvedBy, String incidentRef, String reason, String accessMode, boolean includesSensitive,
            Instant validFrom, Instant validTo, String status, Instant firstUsedAt, Instant endedAt,
            String endReason, Instant notifyDueAt, Instant notifiedAt) {
    }

    private static final String REQUEST_COLUMNS = """
            id, incident_ref, reason, tenant_ids, access_mode, includes_sensitive, requested_hours, requested_by,
            requested_by_display, status, decided_by, decided_by_display, decided_at, decision_note, valid_from,
            valid_to, ended_at, ended_by, end_reason, created_at, requester_security_officer,
            security_review_required, security_review_due_at, reviewed_at, reviewed_by, reviewed_by_display,
            review_note""";
    private static final String ACCESS_COLUMNS = """
            tenant_id, id, request_id, operator_id, operator_display, approved_by, incident_ref, reason, access_mode,
            includes_sensitive, valid_from, valid_to, status, first_used_at, ended_at, end_reason, notify_due_at,
            notified_at""";

    private final SaasDb saas;
    private final PlatformDb platform;

    public BreakGlassStore(SaasDb saas, PlatformDb platform) {
        this.saas = saas;
        this.platform = platform;
    }

    // ------------------------------------------------------------------------------------------------ platform

    public UUID insertRequest(String incidentRef, String reason, List<UUID> tenants, String mode, boolean sensitive,
            int hours, UUID by, String byDisplay, boolean bySecurityOfficer) {
        UUID id = Ids.newId();
        platform.jdbc().sql("""
                        insert into saas.break_glass_request (id, incident_ref, reason, tenant_ids, access_mode,
                               includes_sensitive, requested_hours, requested_by, requested_by_display,
                               requester_security_officer)
                        values (:id, :inc, :why, cast(:tenants as uuid[]), :mode, :sens, :h, :by, :disp, :so)""")
                .param("id", id).param("inc", incidentRef).param("why", reason)
                .param("tenants", tenants.toArray(UUID[]::new)).param("mode", mode).param("sens", sensitive)
                .param("h", hours).param("by", by).param("disp", byDisplay).param("so", bySecurityOfficer).update();
        return id;
    }

    public Optional<RequestRow> request(UUID id, boolean lock) {
        return platform.jdbc().sql("select " + REQUEST_COLUMNS + " from saas.break_glass_request where id = :id"
                        + (lock ? " for update" : ""))
                .param("id", id).query(BreakGlassStore::requestRow).optional();
    }

    public List<RequestRow> requests(String status, int limit) {
        return platform.jdbc().sql("select " + REQUEST_COLUMNS + """
                         from saas.break_glass_request where (cast(:s as text) is null or status = :s)
                        order by created_at desc limit :n""")
                .param("s", status).param("n", limit).query(BreakGlassStore::requestRow).list();
    }

    /** {@code reviewDue} non-null: no SECURITY_OFFICER took part, one must review by then (D-dev3-04). */
    public void approve(UUID id, UUID by, String byDisplay, String note, Instant from, Instant to, Instant reviewDue) {
        platform.jdbc().sql("""
                        update saas.break_glass_request
                           set status = 'APPROVED', decided_by = :by, decided_by_display = :disp, decided_at = now(),
                               decision_note = :note, valid_from = :from, valid_to = :to,
                               security_review_required = :rev, security_review_due_at = :due
                         where id = :id and status = 'REQUESTED'""")
                .param("id", id).param("by", by).param("disp", byDisplay).param("note", note)
                .param("from", Timestamp.from(from)).param("to", Timestamp.from(to))
                .param("rev", reviewDue != null).param("due", reviewDue == null ? null : Timestamp.from(reviewDue))
                .update();
    }

    /** The SECURITY_OFFICER's post-review; false when not required, already done, or by a party (DB CHECK too). */
    public boolean review(UUID id, UUID by, String byDisplay, String note) {
        return platform.jdbc().sql("""
                        update saas.break_glass_request
                           set reviewed_at = now(), reviewed_by = :by, reviewed_by_display = :disp, review_note = :note
                         where id = :id and security_review_required and reviewed_at is null
                           and requested_by <> :by and decided_by is distinct from :by""")
                .param("id", id).param("by", by).param("disp", byDisplay).param("note", note).update() == 1;
    }

    /** Reviews past their due time not alerted yet; marks them alerted (once). */
    public List<RequestRow> claimOverdueReviews(Instant now, int limit) {
        return platform.jdbc().sql("""
                        update saas.break_glass_request set review_overdue_alerted_at = now()
                         where id in (select id from saas.break_glass_request
                                       where security_review_required and reviewed_at is null
                                         and review_overdue_alerted_at is null and security_review_due_at < :now
                                       order by security_review_due_at limit :n for update skip locked)
                        returning """ + " " + REQUEST_COLUMNS)
                .param("now", Timestamp.from(now)).param("n", limit).query(BreakGlassStore::requestRow).list();
    }

    /** Tenant notices not recorded by their 24 h deadline, not alerted yet; marks them alerted (D-dev3-05). */
    public List<AccessRow> claimOverdueNotices(Instant now, int limit) {
        return platform.jdbc().sql("""
                        update saas.break_glass_access set notify_overdue_alerted_at = now()
                         where (tenant_id, id) in (select tenant_id, id from saas.break_glass_access
                                       where notified_at is null and notify_overdue_alerted_at is null
                                         and notify_due_at < :now
                                       order by notify_due_at limit :n for update skip locked)
                        returning """ + " " + ACCESS_COLUMNS)
                .param("now", Timestamp.from(now)).param("n", limit).query(BreakGlassStore::accessRow).list();
    }

    public void decideClosed(UUID id, String status, UUID by, String byDisplay, String note) {
        platform.jdbc().sql("""
                        update saas.break_glass_request
                           set status = :st, decided_by = case when :st = 'REJECTED' then :by else decided_by end,
                               decided_by_display = case when :st = 'REJECTED' then :disp else decided_by_display end,
                               decided_at = coalesce(decided_at, now()), decision_note = :note,
                               end_reason = case when :st = 'CANCELLED' then 'CANCELLED' end,
                               ended_at = case when :st = 'CANCELLED' then now() end,
                               ended_by = case when :st = 'CANCELLED' then :by end
                         where id = :id and status = 'REQUESTED'""")
                .param("id", id).param("st", status).param("by", by).param("disp", byDisplay).param("note", note)
                .update();
    }

    public boolean end(UUID id, String status, String endReason, UUID by) {
        return platform.jdbc().sql("""
                        update saas.break_glass_request
                           set status = :st, end_reason = :r, ended_at = now(), ended_by = :by
                         where id = :id and status = 'APPROVED'""")
                .param("id", id).param("st", status).param("r", endReason).param("by", by).update() == 1;
    }

    public List<RequestRow> dueForExpiry(Instant now, int limit) {
        return platform.jdbc().sql("select " + REQUEST_COLUMNS + """
                         from saas.break_glass_request where status = 'APPROVED' and valid_to <= :now
                        order by valid_to limit :n""")
                .param("now", Timestamp.from(now)).param("n", limit).query(BreakGlassStore::requestRow).list();
    }

    public void insertAccess(UUID tenantId, RequestRow r, Instant from, Instant to, Instant notifyDue) {
        platform.jdbc().sql("""
                        insert into saas.break_glass_access (tenant_id, request_id, operator_id, operator_display,
                               approved_by, incident_ref, reason, access_mode, includes_sensitive, valid_from, valid_to,
                               notify_due_at)
                        values (:t, :r, :op, :disp, :appr, :inc, :why, :mode, :sens, :from, :to, :due)""")
                .param("t", tenantId).param("r", r.id()).param("op", r.requestedBy())
                .param("disp", r.requestedByDisplay()).param("appr", r.decidedBy()).param("inc", r.incidentRef())
                .param("why", r.reason()).param("mode", r.accessMode()).param("sens", r.includesSensitive())
                .param("from", Timestamp.from(from)).param("to", Timestamp.from(to))
                .param("due", Timestamp.from(notifyDue)).update();
    }

    public void markNotified(UUID tenantId, UUID requestId) {
        platform.jdbc().sql("""
                        update saas.break_glass_access set notified_at = now()
                         where tenant_id = :t and request_id = :r and notified_at is null""")
                .param("t", tenantId).param("r", requestId).update();
    }

    public void endAccess(UUID tenantId, UUID requestId, String endReason, String summaryJson) {
        platform.jdbc().sql("""
                        update saas.break_glass_access
                           set status = 'ENDED', ended_at = now(), end_reason = :r, session_summary = cast(:s as jsonb)
                         where tenant_id = :t and request_id = :req and status = 'OPEN'""")
                .param("t", tenantId).param("req", requestId).param("r", endReason).param("s", summaryJson).update();
    }

    public List<AccessRow> accessesOf(UUID requestId) {
        return platform.jdbc().sql("select " + ACCESS_COLUMNS
                        + " from saas.break_glass_access where request_id = :r order by tenant_id")
                .param("r", requestId).query(BreakGlassStore::accessRow).list();
    }

    /** Counts of the operator access log rows of one break-glass session in a tenant. */
    public long[] counts(UUID tenantId, UUID requestId) {
        return platform.jdbc().sql("""
                        select count(*) filter (where action in ('VIEW', 'CHANGE', 'EXPORT', 'UNMASK')),
                               count(*) filter (where action = 'CHANGE'), count(*) filter (where action = 'EXPORT')
                          from saas.operator_access_log
                         where tenant_id = :t and access_type = 'BREAK_GLASS' and operator_session_id = :r""")
                .param("t", tenantId).param("r", requestId)
                .query((rs, n) -> new long[] {rs.getLong(1), rs.getLong(2), rs.getLong(3)}).single();
    }

    // ------------------------------------------------------------------------------- tenant pool (Core's check)

    /** The access row of {@code requestId} in the bound tenant (RLS). */
    public Optional<AccessRow> access(UUID tenantId, UUID requestId) {
        return saas.jdbc().sql("select " + ACCESS_COLUMNS
                        + " from saas.break_glass_access where tenant_id = :t and request_id = :r")
                .param("t", tenantId).param("r", requestId).query(BreakGlassStore::accessRow).optional();
    }

    /** Marks the first use; true when this call did (the session starts). */
    public boolean markUsed(UUID tenantId, UUID requestId) {
        return saas.jdbc().sql("""
                        update saas.break_glass_access set first_used_at = now()
                         where tenant_id = :t and request_id = :r and first_used_at is null""")
                .param("t", tenantId).param("r", requestId).update() == 1;
    }

    // ------------------------------------------------------------------------------------------------ mapping

    private static RequestRow requestRow(ResultSet rs, int n) throws SQLException {
        Array a = rs.getArray(4);
        List<UUID> tenants = a == null ? List.of() : Arrays.asList((UUID[]) a.getArray());
        return new RequestRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), List.copyOf(tenants),
                rs.getString(5), rs.getBoolean(6), rs.getInt(7), rs.getObject(8, UUID.class), rs.getString(9),
                rs.getString(10), rs.getObject(11, UUID.class), rs.getString(12), instant(rs.getTimestamp(13)),
                rs.getString(14), instant(rs.getTimestamp(15)), instant(rs.getTimestamp(16)),
                instant(rs.getTimestamp(17)), rs.getObject(18, UUID.class), rs.getString(19),
                instant(rs.getTimestamp(20)), rs.getBoolean(21), rs.getBoolean(22), instant(rs.getTimestamp(23)),
                instant(rs.getTimestamp(24)), rs.getObject(25, UUID.class), rs.getString(26), rs.getString(27));
    }

    private static AccessRow accessRow(ResultSet rs, int n) throws SQLException {
        return new AccessRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class),
                rs.getObject(4, UUID.class), rs.getString(5), rs.getObject(6, UUID.class), rs.getString(7),
                rs.getString(8), rs.getString(9), rs.getBoolean(10), instant(rs.getTimestamp(11)),
                instant(rs.getTimestamp(12)), rs.getString(13), instant(rs.getTimestamp(14)),
                instant(rs.getTimestamp(15)), rs.getString(16), instant(rs.getTimestamp(17)),
                instant(rs.getTimestamp(18)));
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }
}
