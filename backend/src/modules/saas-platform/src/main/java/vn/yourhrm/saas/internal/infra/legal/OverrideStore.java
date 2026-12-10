package vn.yourhrm.saas.internal.infra.legal;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import vn.yourhrm.saas.internal.domain.legal.OverrideSet;
import vn.yourhrm.saas.internal.domain.legal.ParamOverride;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.shared.common.id.Ids;

/**
 * The tenant's override sets and their lines ({@code saas.legal_param_override_set} / {@code _override}, [T], RLS on
 * {@code app.tenant_id}). {@code yhrm_app_saas} has no DELETE on them: a set's lines are written once, at creation.
 */
@Repository
public class OverrideStore {

    private static final String SET_COLUMNS = """
            id, override_version, status, checked_against_pack_id, workflow_instance_id, activated_at, created_at,
            created_by""";

    private final SaasDb db;

    public OverrideStore(SaasDb db) {
        this.db = db;
    }

    /** The tenant's ACTIVE set (at most one, unique index {@code legal_param_override_set_active_ix}). */
    public Optional<OverrideSet> activeSet() {
        return db.jdbc().sql("select " + SET_COLUMNS + " from saas.legal_param_override_set where status = 'ACTIVE'")
                .query(OverrideStore::set).optional();
    }

    public Optional<OverrideSet> find(UUID id, boolean forUpdate) {
        return db.jdbc().sql("select " + SET_COLUMNS + " from saas.legal_param_override_set where id = :id"
                        + (forUpdate ? " for update" : ""))
                .param("id", id).query(OverrideStore::set).optional();
    }

    /** The tenant's set of {@code version} (any status; the stamped override version of a result). */
    public Optional<OverrideSet> findByVersion(int version) {
        return db.jdbc().sql("select " + SET_COLUMNS
                        + " from saas.legal_param_override_set where override_version = :v")
                .param("v", version).query(OverrideStore::set).optional();
    }

    public List<OverrideSet> sets() {
        return db.jdbc().sql("select " + SET_COLUMNS
                        + " from saas.legal_param_override_set order by override_version desc")
                .query(OverrideStore::set).list();
    }

    public List<ParamOverride> lines(UUID setId) {
        return db.jdbc().sql("""
                        select o.id, o.override_set_id, o.param_key, o.legal_entity_id, o.location_id, o.valid_from,
                               o.valid_to, o.value_num, o.value_text, o.value_json::text as value_json, o.justification,
                               o.evidence_doc_id, d.scalar_type
                          from saas.legal_param_override o
                          join saas.legal_param_definition d on d.param_key = o.param_key
                         where o.override_set_id = :s
                         order by o.param_key, o.legal_entity_id nulls first, o.location_id nulls first, o.valid_from""")
                .param("s", setId)
                .query((rs, n) -> new ParamOverride(rs.getObject("id", UUID.class),
                        rs.getObject("override_set_id", UUID.class), rs.getString("param_key"),
                        rs.getObject("legal_entity_id", UUID.class), rs.getObject("location_id", UUID.class),
                        rs.getObject("valid_from", LocalDate.class), rs.getObject("valid_to", LocalDate.class),
                        LegalJson.decode(rs, rs.getString("scalar_type")), rs.getString("justification"),
                        rs.getObject("evidence_doc_id", UUID.class)))
                .list();
    }

    /** Next {@code override_version} of the tenant (monotonic, stamped on results). */
    public int nextVersion() {
        return db.jdbc().sql("select coalesce(max(override_version), 0) + 1 from saas.legal_param_override_set")
                .query(Integer.class).single();
    }

    public UUID insertSet(UUID tenantId, int version, UUID createdBy) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into saas.legal_param_override_set (tenant_id, id, override_version, status, created_by)
                        values (:t, :id, :v, 'DRAFT', :by)""")
                .param("t", tenantId).param("id", id).param("v", version).param("by", createdBy).update();
        return id;
    }

    public void insertLine(UUID tenantId, UUID setId, ParamOverride o) {
        Object v = o.value();
        boolean num = v instanceof Number;
        boolean text = v instanceof String;
        db.jdbc().sql("""
                        insert into saas.legal_param_override (tenant_id, id, override_set_id, legal_entity_id,
                               location_id, param_key, valid_from, valid_to, value_num, value_text, value_json,
                               justification, evidence_doc_id)
                        values (:t, :id, :s, :le, :loc, :k, :from, :to, :num, :text, cast(:json as jsonb), :why, :doc)""")
                .param("t", tenantId).param("id", Ids.newId()).param("s", setId)
                .param("le", o.legalEntityId()).param("loc", o.locationId()).param("k", o.key())
                .param("from", o.validFrom()).param("to", o.validTo())
                .param("num", num ? new java.math.BigDecimal(v.toString()) : null)
                .param("text", text ? v : null)
                .param("json", num || text ? null : LegalJson.write(v))
                .param("why", o.justification()).param("doc", o.evidenceDocId())
                .update();
    }

    public void updateStatus(UUID id, String status, UUID workflowInstanceId) {
        db.jdbc().sql("""
                        update saas.legal_param_override_set
                           set status = :st, workflow_instance_id = coalesce(:wf, workflow_instance_id)
                         where id = :id""")
                .param("st", status).param("wf", workflowInstanceId).param("id", id).update();
    }

    /** ACTIVE with the pack its FLOOR / CAP lines were checked against; the caller superseded the previous set. */
    public void activate(UUID id, UUID checkedAgainstPackId) {
        db.jdbc().sql("""
                        update saas.legal_param_override_set
                           set status = 'ACTIVE', checked_against_pack_id = :p, activated_at = now()
                         where id = :id""")
                .param("p", checkedAgainstPackId).param("id", id).update();
    }

    private static OverrideSet set(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        java.sql.Timestamp activated = rs.getTimestamp("activated_at");
        return new OverrideSet(rs.getObject("id", UUID.class), rs.getInt("override_version"), rs.getString("status"),
                rs.getObject("checked_against_pack_id", UUID.class), rs.getObject("workflow_instance_id", UUID.class),
                activated == null ? null : activated.toInstant(), rs.getTimestamp("created_at").toInstant(),
                rs.getObject("created_by", UUID.class));
    }
}
