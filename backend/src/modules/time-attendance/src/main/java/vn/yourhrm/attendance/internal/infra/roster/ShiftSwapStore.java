package vn.yourhrm.attendance.internal.infra.roster;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.attendance.internal.infra.AttDb;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/** SQL of {@code att.shift_swap_request} (BR-ATT-019). Runs inside the caller's T&amp;A transaction. */
@Component
public class ShiftSwapStore {

    public record SwapRow(UUID id, UUID rosterId, UUID legalEntityId, UUID orgUnitId, UUID requesterEmploymentId,
            LocalDate requesterDate, UUID partnerEmploymentId, LocalDate partnerDate, Map<UUID, Integer> lineVersions,
            String reasonText, String status, Instant partnerAnsweredAt, String partnerNote, UUID workflowInstanceId,
            Instant decidedAt, UUID decidedBy, String failureReason, Instant createdAt, UUID createdBy, int version) {

        public boolean pending() {
            return "PENDING_PARTNER".equals(status) || "PENDING_APPROVAL".equals(status);
        }
    }

    public record NewSwap(UUID rosterId, UUID legalEntityId, UUID orgUnitId, UUID requesterEmploymentId,
            LocalDate requesterDate, UUID partnerEmploymentId, LocalDate partnerDate, Map<UUID, Integer> lineVersions,
            String reasonText) {
    }

    private static final String COLUMNS = """
            select id, roster_id, legal_entity_id, org_unit_id, requester_employment_id, requester_date,
                   partner_employment_id, partner_date, line_versions::text, reason_text, status, partner_answered_at,
                   partner_note, workflow_instance_id, decided_at, decided_by, failure_reason, created_at, created_by,
                   version
              from att.shift_swap_request
            """;

    private final AttDb db;
    private final JsonMapper json;

    public ShiftSwapStore(AttDb db, JsonMapper json) {
        this.db = db;
        this.json = json;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID user() {
        return TenantContext.current().userAccountId();
    }

    public UUID insert(NewSwap s) {
        UUID id = Ids.newId();
        Map<String, Integer> versions = new LinkedHashMap<>();
        s.lineVersions().forEach((k, v) -> versions.put(k.toString(), v));
        db.jdbc().sql("""
                        insert into att.shift_swap_request (tenant_id, id, roster_id, legal_entity_id, org_unit_id,
                               requester_employment_id, requester_date, partner_employment_id, partner_date,
                               line_versions, reason_text, created_by, updated_by)
                        values (:t, :id, :r, :le, :ou, :re, :rd, :pe, :pd, cast(:lv as jsonb), :reason, :by, :by)""")
                .param("t", tenant()).param("id", id).param("r", s.rosterId()).param("le", s.legalEntityId())
                .param("ou", s.orgUnitId()).param("re", s.requesterEmploymentId()).param("rd", s.requesterDate())
                .param("pe", s.partnerEmploymentId()).param("pd", s.partnerDate())
                .param("lv", json.writeValueAsString(versions)).param("reason", s.reasonText()).param("by", user())
                .update();
        return id;
    }

    public Optional<SwapRow> find(UUID id) {
        return db.jdbc().sql(COLUMNS + " where tenant_id = :t and id = :id").param("t", tenant()).param("id", id)
                .query(this::row).optional();
    }

    public Optional<SwapRow> lock(UUID id) {
        return db.jdbc().sql(COLUMNS + " where tenant_id = :t and id = :id for update").param("t", tenant())
                .param("id", id).query(this::row).optional();
    }

    /** Requests where one of the employments is requester or partner, newest first. */
    public List<SwapRow> ofEmployments(Collection<UUID> employmentIds) {
        if (employmentIds.isEmpty()) {
            return List.of();
        }
        return db.jdbc().sql(COLUMNS + """
                         where tenant_id = :t and (requester_employment_id in (:e) or partner_employment_id in (:e))
                         order by created_at desc, id desc limit 200""")
                .param("t", tenant()).param("e", employmentIds).query(this::row).list();
    }

    /** Requests of rosters of an org unit (any when null) touching {@code [from, to]}. */
    public List<SwapRow> list(UUID orgUnitId, String status, LocalDate from, LocalDate to) {
        return db.jdbc().sql(COLUMNS + """
                         where tenant_id = :t and (cast(:ou as uuid) is null or org_unit_id = :ou)
                           and (cast(:st as text) is null or status = :st)
                           and (requester_date between :f and :to or partner_date between :f and :to)
                         order by created_at desc, id desc""")
                .param("t", tenant()).param("ou", orgUnitId).param("st", status).param("f", from).param("to", to)
                .query(this::row).list();
    }

    /** Pending requests that involve one of the employments on one of the dates. */
    public List<SwapRow> pendingTouching(Collection<UUID> employmentIds, Collection<LocalDate> dates) {
        return db.jdbc().sql(COLUMNS + """
                         where tenant_id = :t and status in ('PENDING_PARTNER','PENDING_APPROVAL')
                           and (requester_employment_id in (:e) or partner_employment_id in (:e))
                           and (requester_date in (:d) or partner_date in (:d))""")
                .param("t", tenant()).param("e", employmentIds).param("d", dates).query(this::row).list();
    }

    /** Moves {@code from} to {@code to}; false when the request is no longer in {@code from}. */
    public boolean transition(UUID id, String from, String to) {
        return db.jdbc().sql("""
                        update att.shift_swap_request set status = :to, updated_by = :by, version = version + 1
                         where tenant_id = :t and id = :id and status = :from""")
                .param("to", to).param("by", user()).param("t", tenant()).param("id", id).param("from", from)
                .update() == 1;
    }

    public void partnerAnswer(UUID id, String status, String note) {
        db.jdbc().sql("""
                        update att.shift_swap_request set status = :s, partner_answered_at = now(), partner_note = :n,
                               updated_by = :by, version = version + 1
                         where tenant_id = :t and id = :id and status = 'PENDING_PARTNER'""")
                .param("s", status).param("n", note).param("by", user()).param("t", tenant()).param("id", id)
                .update();
    }

    public void setWorkflow(UUID id, UUID instanceId) {
        db.jdbc().sql("update att.shift_swap_request set workflow_instance_id = :w where tenant_id = :t and id = :id")
                .param("w", instanceId).param("t", tenant()).param("id", id).update();
    }

    public void decide(UUID id, String status, UUID decidedBy, String failureReason) {
        db.jdbc().sql("""
                        update att.shift_swap_request set status = :s, decided_at = now(), decided_by = :d,
                               failure_reason = :f, updated_by = :by, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("s", status).param("d", decidedBy).param("f", failureReason).param("by", user())
                .param("t", tenant()).param("id", id).update();
    }

    private SwapRow row(ResultSet rs, int n) throws SQLException {
        Map<String, Integer> raw = json.readValue(rs.getString(9), new TypeReference<Map<String, Integer>>() {
        });
        Map<UUID, Integer> versions = new LinkedHashMap<>();
        raw.forEach((k, v) -> versions.put(UUID.fromString(k), v));
        return new SwapRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class),
                rs.getObject(4, UUID.class), rs.getObject(5, UUID.class), rs.getObject(6, LocalDate.class),
                rs.getObject(7, UUID.class), rs.getObject(8, LocalDate.class), versions, rs.getString(10),
                rs.getString(11), instant(rs.getTimestamp(12)), rs.getString(13), rs.getObject(14, UUID.class),
                instant(rs.getTimestamp(15)), rs.getObject(16, UUID.class), rs.getString(17),
                instant(rs.getTimestamp(18)), rs.getObject(19, UUID.class), rs.getInt(20));
    }

    private static Instant instant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }
}
