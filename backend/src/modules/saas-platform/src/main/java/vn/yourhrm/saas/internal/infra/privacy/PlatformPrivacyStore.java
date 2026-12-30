package vn.yourhrm.saas.internal.infra.privacy;

import static vn.yourhrm.saas.internal.infra.privacy.ConsentStore.ts;

import com.fasterxml.jackson.annotation.JsonRawValue;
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
import vn.yourhrm.saas.internal.infra.privacy.RetentionStore.PolicyRow;

/**
 * Operator back-office side of the privacy registers ({@link PlatformDb}, platform transaction with the operator
 * bound): the global retention register (sentinel-tenant rows of {@code saas.retention_policy}) and the breach
 * incident register ({@code saas.security_incident}, {@code saas.security_incident_tenant}). Every change is written
 * to {@code saas.platform_audit_event}.
 */
@Repository
public class PlatformPrivacyStore {

    public record IncidentRow(UUID id, String title, String description, String severity, String status,
            boolean personalDataBreach, List<String> dataCategories, Integer affectedSubjectsEstimate,
            Instant detectedAt, Instant confirmedAt, Instant containedAt, Instant closedAt, Instant tenantNoticeDueAt,
            Instant authorityNoticeDueAt, Instant authorityNotifiedAt, String authorityReference,
            @JsonRawValue String checklist, @JsonRawValue String evidence, @JsonRawValue String timeline,
            UUID reportedBy, int version) {
    }

    public record AffectedTenant(UUID tenantId, String tenantName, Instant noticeDueAt, Instant notifiedAt,
            String noticeChannel) {
    }

    private final PlatformDb db;

    public PlatformPrivacyStore(PlatformDb db) {
        this.db = db;
    }

    // ------------------------------------------------------------------------------------------------ retention

    public List<PolicyRow> globalPolicies() {
        return db.jdbc().sql("""
                        select data_category, saas.retention_iso(retention_period), saas.retention_iso(legal_floor),
                               anchor_event, action, apply_enabled from saas.retention_policy
                         where tenant_id = sys.global_tenant_id() order by data_category""")
                .query((rs, n) -> new PolicyRow(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), true, rs.getBoolean(6)))
                .list();
    }

    /**
     * Switches the apply mode of {@code category} on the platform row and every tenant override of it (a category
     * decision of PO + DPO, D-dev2-12); returns how many rows changed.
     */
    public int setApplyEnabled(String category, boolean enabled) {
        return db.jdbc().sql("""
                        update saas.retention_policy set apply_enabled = :e
                         where data_category = :c and apply_enabled <> :e""")
                .param("e", enabled).param("c", category).update();
    }

    /** Insert or replace the platform row of {@code category}; the DB CHECK refuses a period below the floor. */
    public void upsertGlobalPolicy(String category, String period, String floor, String anchor, String action) {
        db.jdbc().sql("""
                        insert into saas.retention_policy (tenant_id, data_category, retention_period, legal_floor,
                               anchor_event, action)
                        values (sys.global_tenant_id(), :c, cast(:p as interval), cast(:f as interval), :a, :act)
                        on conflict (tenant_id, data_category) do update
                           set retention_period = excluded.retention_period, legal_floor = excluded.legal_floor,
                               anchor_event = excluded.anchor_event, action = excluded.action""")
                .param("c", category).param("p", period).param("f", floor).param("a", anchor).param("act", action)
                .update();
    }

    // ------------------------------------------------------------------------------------------------ incidents

    private static final String COLS = """
            id, title, description, severity, status, is_personal_data_breach, data_categories,
            affected_subjects_estimate, detected_at, confirmed_at, contained_at, closed_at, tenant_notice_due_at,
            authority_notice_due_at, authority_notified_at, authority_reference, checklist::text as cl,
            evidence::text as ev, timeline::text as tl, reported_by, version""";

    private static IncidentRow incident(ResultSet rs, int n) throws SQLException {
        Array cats = rs.getArray("data_categories");
        return new IncidentRow(rs.getObject("id", UUID.class), rs.getString("title"), rs.getString("description"),
                rs.getString("severity"), rs.getString("status"), rs.getBoolean("is_personal_data_breach"),
                cats == null ? List.of() : Arrays.asList((String[]) cats.getArray()),
                (Integer) rs.getObject("affected_subjects_estimate"), ts(rs, "detected_at"), ts(rs, "confirmed_at"),
                ts(rs, "contained_at"), ts(rs, "closed_at"), ts(rs, "tenant_notice_due_at"),
                ts(rs, "authority_notice_due_at"), ts(rs, "authority_notified_at"), rs.getString("authority_reference"),
                rs.getString("cl"), rs.getString("ev"), rs.getString("tl"), rs.getObject("reported_by", UUID.class),
                rs.getInt("version"));
    }

    public UUID insertIncident(String title, String description, String severity, boolean personalData,
            List<String> categories, Integer estimate, Instant detectedAt, Instant authorityDue, long packVersion,
            String checklist, String timeline, UUID operator) {
        return db.jdbc().sql("""
                        insert into saas.security_incident (title, description, severity, is_personal_data_breach,
                               data_categories, affected_subjects_estimate, detected_at, authority_notice_due_at,
                               deadline_pack_version, checklist, timeline, reported_by)
                        values (:t, :d, :s, :pd, cast(:cats as text[]), :est, :det, :due, :pv, cast(:cl as jsonb),
                                cast(:tl as jsonb), :op)
                        returning id""")
                .param("t", title).param("d", description).param("s", severity).param("pd", personalData)
                .param("cats", toArray(categories)).param("est", estimate).param("det", Timestamp.from(detectedAt))
                .param("due", Timestamp.from(authorityDue)).param("pv", packVersion).param("cl", checklist)
                .param("tl", timeline).param("op", operator)
                .query(UUID.class).single();
    }

    private static String toArray(List<String> values) {
        StringBuilder b = new StringBuilder("{");
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                b.append(',');
            }
            b.append('"').append(values.get(i).replace("\\", "\\\\").replace("\"", "\\\"")).append('"');
        }
        return b.append('}').toString();
    }

    public List<IncidentRow> incidents() {
        return db.jdbc().sql("select " + COLS + " from saas.security_incident order by detected_at desc")
                .query(PlatformPrivacyStore::incident).list();
    }

    public Optional<IncidentRow> incidentForUpdate(UUID id) {
        return db.jdbc().sql("select " + COLS + " from saas.security_incident where id = :id for update")
                .param("id", id).query(PlatformPrivacyStore::incident).optional();
    }

    public Optional<IncidentRow> incident(UUID id) {
        return db.jdbc().sql("select " + COLS + " from saas.security_incident where id = :id")
                .param("id", id).query(PlatformPrivacyStore::incident).optional();
    }

    /** Writes the mutable state of the incident (status, dates, authority notice, JSON lists). */
    public void updateIncident(IncidentRow r) {
        db.jdbc().sql("""
                        update saas.security_incident set status = :s, severity = :sev, confirmed_at = :conf,
                               contained_at = :cont, closed_at = :closed, tenant_notice_due_at = :tdue,
                               authority_notified_at = :an, authority_reference = :aref,
                               checklist = cast(:cl as jsonb), evidence = cast(:ev as jsonb),
                               timeline = cast(:tl as jsonb), version = version + 1
                         where id = :id""")
                .param("id", r.id()).param("s", r.status()).param("sev", r.severity())
                .param("conf", tsOrNull(r.confirmedAt())).param("cont", tsOrNull(r.containedAt()))
                .param("closed", tsOrNull(r.closedAt())).param("tdue", tsOrNull(r.tenantNoticeDueAt()))
                .param("an", tsOrNull(r.authorityNotifiedAt())).param("aref", r.authorityReference())
                .param("cl", r.checklist()).param("ev", r.evidence()).param("tl", r.timeline())
                .update();
    }

    private static Timestamp tsOrNull(Instant i) {
        return i == null ? null : Timestamp.from(i);
    }

    public boolean tenantExists(UUID tenant) {
        return db.jdbc().sql("select exists (select 1 from saas.tenant where id = :t)").param("t", tenant)
                .query(Boolean.class).single();
    }

    public void addAffectedTenant(UUID incident, UUID tenant, String summaryJson, Instant noticeDue) {
        db.jdbc().sql("""
                        insert into saas.security_incident_tenant (tenant_id, incident_id, summary, notice_due_at)
                        values (:t, :i, cast(:s as jsonb), :due)
                        on conflict (tenant_id, incident_id) do update
                           set summary = excluded.summary, notice_due_at = excluded.notice_due_at""")
                .param("t", tenant).param("i", incident).param("s", summaryJson).param("due", tsOrNull(noticeDue))
                .update();
    }

    public void refreshAffected(UUID incident, String summaryJson, Instant noticeDue) {
        db.jdbc().sql("""
                        update saas.security_incident_tenant set summary = cast(:s as jsonb), notice_due_at = :due
                         where incident_id = :i""")
                .param("i", incident).param("s", summaryJson).param("due", tsOrNull(noticeDue)).update();
    }

    public int markNotified(UUID incident, UUID tenant, String channel, String text, UUID operator) {
        return db.jdbc().sql("""
                        update saas.security_incident_tenant set notified_at = now(), notified_by = :op,
                               notice_channel = :ch, notice_text = :txt
                         where incident_id = :i and tenant_id = :t""")
                .param("i", incident).param("t", tenant).param("op", operator).param("ch", channel)
                .param("txt", text).update();
    }

    public List<AffectedTenant> affected(UUID incident) {
        return db.jdbc().sql("""
                        select it.tenant_id, t.name, it.notice_due_at, it.notified_at, it.notice_channel
                          from saas.security_incident_tenant it
                          left join saas.tenant t on t.id = it.tenant_id
                         where it.incident_id = :i order by t.name""")
                .param("i", incident)
                .query((rs, n) -> new AffectedTenant(rs.getObject(1, UUID.class), rs.getString(2),
                        ts(rs, "notice_due_at"), ts(rs, "notified_at"), rs.getString(5)))
                .list();
    }

    public void audit(UUID operator, UUID tenant, String action, String detailJson) {
        db.jdbc().sql("""
                        insert into saas.platform_audit_event (actor_type, actor_id, tenant_id, action, detail)
                        values ('OPERATOR', :op, :t, :a, cast(:d as jsonb))""")
                .param("op", operator).param("t", tenant).param("a", action).param("d", detailJson).update();
    }
}
