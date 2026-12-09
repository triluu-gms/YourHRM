package vn.yourhrm.saas.internal.infra.legal;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import vn.yourhrm.saas.internal.domain.legal.OverrideLevel;
import vn.yourhrm.saas.internal.domain.legal.OverrideRule;
import vn.yourhrm.saas.internal.domain.legal.ParamDefinition;
import vn.yourhrm.saas.internal.domain.legal.ParamOverride;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.shared.common.id.Ids;

/**
 * Legal pack authoring as the operator back-office role {@code yhrm_platform} (P10, US-SAAS-031/032): packs in any
 * status, their values and MAP rows, the key catalogue, and the ACTIVE override sets of every tenant (read through the
 * {@code platform_all} policies) for the bound check at publication. The database refuses content changes of a pack
 * that left DRAFT / IN_TEST and every change of a published pack except its status move
 * ({@code saas.tg_legal_pack_immutable}).
 */
@Repository
public class PackAuthoringStore {

    /** A pack as the back-office sees it. */
    public record PackRow(UUID id, String packCode, long version, String title, String status, String legalReferences,
            UUID supersedesPackId, String testSuiteRef, UUID createdBy, UUID approvedBy, java.time.Instant publishedAt,
            String contentSha256) {
    }

    /** A value of a pack with its decoded value and, for a MAP held in rows, the rows. */
    public record ValueRow(UUID id, String key, LocalDate validFrom, LocalDate validTo, Object value, String legalRef,
            String note, Map<String, Object> rows) {
    }

    /** A line of a tenant's ACTIVE override set. */
    public record ActiveLine(UUID tenantId, UUID overrideSetId, int overrideVersion, ParamOverride line) {
    }

    private static final String PACK_COLUMNS = """
            id, pack_code, pack_version, title, status, legal_references::text as legal_references, supersedes_pack_id,
            test_suite_ref, created_by, approved_by, published_at, content_sha256""";

    private final PlatformDb db;

    public PackAuthoringStore(PlatformDb db) {
        this.db = db;
    }

    // ---------------------------------------------------------------- packs

    public List<PackRow> packs(String packCode) {
        return db.jdbc().sql("select " + PACK_COLUMNS + " from saas.legal_param_pack where pack_code = :c"
                        + " order by pack_version desc")
                .param("c", packCode).query(PackAuthoringStore::pack).list();
    }

    public Optional<PackRow> pack(UUID id, boolean forUpdate) {
        return db.jdbc().sql("select " + PACK_COLUMNS + " from saas.legal_param_pack where id = :id"
                        + (forUpdate ? " for update" : ""))
                .param("id", id).query(PackAuthoringStore::pack).optional();
    }

    /** The PUBLISHED pack of {@code packCode}, locked: publication moves it to SUPERSEDED. */
    public Optional<PackRow> publishedForUpdate(String packCode) {
        return db.jdbc().sql("select " + PACK_COLUMNS + " from saas.legal_param_pack"
                        + " where pack_code = :c and status = 'PUBLISHED' for update")
                .param("c", packCode).query(PackAuthoringStore::pack).optional();
    }

    public long nextVersion(String packCode) {
        return db.jdbc().sql("select coalesce(max(pack_version), 0) + 1 from saas.legal_param_pack where pack_code = :c")
                .param("c", packCode).query(Long.class).single();
    }

    public UUID insertPack(String packCode, long version, String title, String legalReferencesJson,
            UUID supersedesPackId, UUID createdBy) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into saas.legal_param_pack (id, pack_code, pack_version, title, legal_references,
                               supersedes_pack_id, created_by)
                        values (:id, :c, :v, :t, cast(:refs as jsonb), :sup, :by)""")
                .param("id", id).param("c", packCode).param("v", version).param("t", title)
                .param("refs", legalReferencesJson).param("sup", supersedesPackId).param("by", createdBy)
                .update();
        return id;
    }

    /** Copies every value and MAP row of {@code fromPack} into {@code toPack} (packs are cumulative snapshots). */
    public int copyContent(UUID fromPack, UUID toPack) {
        List<UUID[]> pairs = db.jdbc().sql("select id from saas.legal_param_value where pack_id = :p order by id")
                .param("p", fromPack).query(UUID.class).list().stream()
                .map(old -> new UUID[] {old, Ids.newId()}).toList();
        for (UUID[] p : pairs) {
            db.jdbc().sql("""
                            insert into saas.legal_param_value (id, pack_id, param_key, valid_from, valid_to, value_num,
                                   value_text, value_json, legal_ref, note)
                            select :new, :to, param_key, valid_from, valid_to, value_num, value_text, value_json,
                                   legal_ref, note
                              from saas.legal_param_value where id = :old""")
                    .param("new", p[1]).param("to", toPack).param("old", p[0]).update();
            db.jdbc().sql("""
                            insert into saas.legal_param_table_row (value_id, row_key, row_value)
                            select :new, row_key, row_value from saas.legal_param_table_row where value_id = :old""")
                    .param("new", p[1]).param("old", p[0]).update();
        }
        return pairs.size();
    }

    public void setStatus(UUID id, String status) {
        db.jdbc().sql("update saas.legal_param_pack set status = :s where id = :id")
                .param("s", status).param("id", id).update();
    }

    public void toTest(UUID id, String testSuiteRef) {
        db.jdbc().sql("update saas.legal_param_pack set status = 'IN_TEST', test_suite_ref = :ref where id = :id")
                .param("ref", testSuiteRef).param("id", id).update();
    }

    public void approve(UUID id, UUID approver) {
        db.jdbc().sql("update saas.legal_param_pack set status = 'APPROVED', approved_by = :by where id = :id")
                .param("by", approver).param("id", id).update();
    }

    public void publish(UUID id, String contentSha256) {
        db.jdbc().sql("""
                        update saas.legal_param_pack set status = 'PUBLISHED', published_at = now(),
                               content_sha256 = :sha where id = :id""")
                .param("sha", contentSha256).param("id", id).update();
    }

    // ---------------------------------------------------------------- values

    public List<ValueRow> values(UUID packId) {
        List<ValueRow> values = db.jdbc().sql("""
                        select v.id, v.param_key, v.valid_from, v.valid_to, v.value_num, v.value_text,
                               v.value_json::text as value_json, v.legal_ref, v.note, d.scalar_type
                          from saas.legal_param_value v
                          join saas.legal_param_definition d on d.param_key = v.param_key
                         where v.pack_id = :p
                         order by v.param_key, v.valid_from""")
                .param("p", packId).query(PackAuthoringStore::value).list();
        Map<UUID, Map<String, Object>> rows = new LinkedHashMap<>();
        db.jdbc().sql("""
                        select r.value_id, r.row_key, r.row_value::text from saas.legal_param_table_row r
                          join saas.legal_param_value v on v.id = r.value_id
                         where v.pack_id = :p order by r.value_id, r.row_key""")
                .param("p", packId)
                .query((rs, n) -> rows.computeIfAbsent(rs.getObject(1, UUID.class), k -> new LinkedHashMap<>())
                        .put(rs.getString(2), LegalJson.parse(rs.getString(3))))
                .list();
        return values.stream().map(v -> new ValueRow(v.id(), v.key(), v.validFrom(), v.validTo(), v.value(),
                v.legalRef(), v.note(), rows.getOrDefault(v.id(), Map.of()))).toList();
    }

    public Optional<UUID> valuePack(UUID valueId) {
        return db.jdbc().sql("select pack_id from saas.legal_param_value where id = :id")
                .param("id", valueId).query(UUID.class).optional();
    }

    /**
     * Inserts a value; a BOOL goes to {@code value_text} ({@code true}/{@code false}), a number to {@code value_num},
     * a string to {@code value_text}, anything else (object, array) to {@code value_json}.
     */
    public UUID insertValue(UUID packId, String key, LocalDate from, LocalDate to, Object value, String legalRef,
            String note, Map<String, Object> rows) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into saas.legal_param_value (id, pack_id, param_key, valid_from, valid_to, value_num,
                               value_text, value_json, legal_ref, note)
                        values (:id, :p, :k, :from, :to, :num, :text, cast(:json as jsonb), :ref, :note)""")
                .param("id", id).param("p", packId).param("k", key).param("from", from).param("to", to)
                .param("num", value instanceof Number n ? new BigDecimal(n.toString()) : null)
                .param("text", value instanceof String || value instanceof Boolean ? value.toString() : null)
                .param("json", value instanceof Number || value instanceof String || value instanceof Boolean
                        ? null : LegalJson.write(value))
                .param("ref", legalRef).param("note", note)
                .update();
        rows.forEach((rowKey, rowValue) -> db.jdbc().sql("""
                        insert into saas.legal_param_table_row (value_id, row_key, row_value)
                        values (:v, :k, cast(:val as jsonb))""")
                .param("v", id).param("k", rowKey).param("val", LegalJson.write(rowValue)).update());
        return id;
    }

    public void deleteValue(UUID valueId) {
        db.jdbc().sql("delete from saas.legal_param_table_row where value_id = :id").param("id", valueId).update();
        db.jdbc().sql("delete from saas.legal_param_value where id = :id").param("id", valueId).update();
    }

    // ---------------------------------------------------------------- definitions

    public Map<String, ParamDefinition> definitions() {
        Map<String, ParamDefinition> defs = new LinkedHashMap<>();
        db.jdbc().sql("""
                        select param_key, domain_code, value_type, scalar_type, unit, override_rule, override_scope,
                               description_vi, description_en
                          from saas.legal_param_definition order by param_key""")
                .query((rs, n) -> defs.put(rs.getString(1), new ParamDefinition(rs.getString(1), rs.getString(2),
                        rs.getString(3), rs.getString(4), rs.getString(5), OverrideRule.valueOf(rs.getString(6)),
                        rs.getString(7) == null ? null : OverrideLevel.valueOf(rs.getString(7)), rs.getString(8),
                        rs.getString(9))))
                .list();
        return defs;
    }

    /** A new key of the catalogue; an existing key is never redefined (packs that use it are immutable). */
    public boolean insertDefinition(ParamDefinition d) {
        return db.jdbc().sql("""
                        insert into saas.legal_param_definition (param_key, domain_code, value_type, scalar_type, unit,
                               override_rule, override_scope, description_vi, description_en)
                        values (:k, :dom, :vt, :st, :unit, :rule, :scope, :vi, :en)
                        on conflict (param_key) do nothing""")
                .param("k", d.key()).param("dom", d.domainCode()).param("vt", d.valueType())
                .param("st", d.scalarType()).param("unit", d.unit()).param("rule", d.overrideRule().name())
                .param("scope", d.overrideScope() == null ? null : d.overrideScope().name())
                .param("vi", d.descriptionVi()).param("en", d.descriptionEn())
                .update() == 1;
    }

    // ---------------------------------------------------------------- tenants' overrides (all tenants)

    /** Lines of every tenant's ACTIVE override set for the {@code keys} (FLOOR / CAP keys of a new pack). */
    public List<ActiveLine> activeLines(List<String> keys) {
        if (keys.isEmpty()) {
            return List.of();
        }
        return db.jdbc().sql("""
                        select s.tenant_id, s.id as set_id, s.override_version, o.id, o.param_key, o.legal_entity_id,
                               o.location_id, o.valid_from, o.valid_to, o.value_num, o.value_text,
                               o.value_json::text as value_json, o.justification, o.evidence_doc_id, d.scalar_type
                          from saas.legal_param_override_set s
                          join saas.legal_param_override o on o.tenant_id = s.tenant_id and o.override_set_id = s.id
                          join saas.legal_param_definition d on d.param_key = o.param_key
                         where s.status = 'ACTIVE' and o.param_key in (:keys)
                         order by s.tenant_id, o.param_key, o.valid_from""")
                .param("keys", keys)
                .query((rs, n) -> new ActiveLine(rs.getObject("tenant_id", UUID.class),
                        rs.getObject("set_id", UUID.class), rs.getInt("override_version"),
                        new ParamOverride(rs.getObject("id", UUID.class), rs.getObject("set_id", UUID.class),
                                rs.getString("param_key"), rs.getObject("legal_entity_id", UUID.class),
                                rs.getObject("location_id", UUID.class), rs.getObject("valid_from", LocalDate.class),
                                rs.getObject("valid_to", LocalDate.class),
                                LegalJson.decode(rs, rs.getString("scalar_type")), rs.getString("justification"),
                                rs.getObject("evidence_doc_id", UUID.class))))
                .list();
    }

    private static PackRow pack(ResultSet rs, int n) throws SQLException {
        Timestamp published = rs.getTimestamp("published_at");
        return new PackRow(rs.getObject("id", UUID.class), rs.getString("pack_code"), rs.getLong("pack_version"),
                rs.getString("title"), rs.getString("status"), rs.getString("legal_references"),
                rs.getObject("supersedes_pack_id", UUID.class), rs.getString("test_suite_ref"),
                rs.getObject("created_by", UUID.class), rs.getObject("approved_by", UUID.class),
                published == null ? null : published.toInstant(), rs.getString("content_sha256"));
    }

    private static ValueRow value(ResultSet rs, int n) throws SQLException {
        return new ValueRow(rs.getObject("id", UUID.class), rs.getString("param_key"),
                rs.getObject("valid_from", LocalDate.class), rs.getObject("valid_to", LocalDate.class),
                LegalJson.decode(rs, rs.getString("scalar_type")), rs.getString("legal_ref"), rs.getString("note"),
                Map.of());
    }
}
