package vn.yourhrm.saas.internal.infra.legal;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import vn.yourhrm.saas.internal.domain.legal.DatedValue;
import vn.yourhrm.saas.internal.domain.legal.LegalPack;
import vn.yourhrm.saas.internal.domain.legal.OverrideLevel;
import vn.yourhrm.saas.internal.domain.legal.OverrideRule;
import vn.yourhrm.saas.internal.domain.legal.ParamDefinition;
import vn.yourhrm.saas.internal.infra.SaasDb;

/**
 * Read access to the global legal packs ({@code saas.legal_param_*}, [G], no RLS) as {@code yhrm_app_saas}, which has
 * SELECT only: packs are authored by the operator back-office ({@code yhrm_platform}). Only packs that were published
 * (PUBLISHED, SUPERSEDED) are ever served to tenants; a WITHDRAWN pack is never used.
 */
@Repository
public class LegalPackStore {

    private static final String PACK_COLUMNS = """
            id, pack_code, pack_version, title, status, legal_references::text as legal_references, published_at""";

    private final SaasDb db;

    public LegalPackStore(SaasDb db) {
        this.db = db;
    }

    /** The latest PUBLISHED pack of {@code packCode}: the current pack for every date (packs are cumulative). */
    public Optional<LegalPack> currentPack(String packCode) {
        return db.jdbc().sql("select " + PACK_COLUMNS + """
                         from saas.legal_param_pack
                        where pack_code = :c and status = 'PUBLISHED'
                        order by pack_version desc limit 1""")
                .param("c", packCode).query(LegalPackStore::pack).optional();
    }

    /** A pack that was published (current or superseded) by version. */
    public Optional<LegalPack> publishedPack(String packCode, long version) {
        return db.jdbc().sql("select " + PACK_COLUMNS + """
                         from saas.legal_param_pack
                        where pack_code = :c and pack_version = :v and status in ('PUBLISHED', 'SUPERSEDED')""")
                .param("c", packCode).param("v", version).query(LegalPackStore::pack).optional();
    }

    /** Every pack that was published, newest first (withdrawn ones included, so the history is complete). */
    public List<LegalPack> publishedPacks(String packCode) {
        return db.jdbc().sql("select " + PACK_COLUMNS + """
                         from saas.legal_param_pack
                        where pack_code = :c and status in ('PUBLISHED', 'SUPERSEDED', 'WITHDRAWN')
                        order by pack_version desc""")
                .param("c", packCode).query(LegalPackStore::pack).list();
    }

    /** The active key catalogue. */
    public Map<String, ParamDefinition> definitions() {
        return db.jdbc().sql("""
                        select param_key, domain_code, value_type, scalar_type, unit, override_rule, override_scope,
                               description_vi, description_en
                          from saas.legal_param_definition where is_active order by param_key""")
                .query((rs, n) -> new ParamDefinition(rs.getString("param_key"), rs.getString("domain_code"),
                        rs.getString("value_type"), rs.getString("scalar_type"), rs.getString("unit"),
                        OverrideRule.valueOf(rs.getString("override_rule")),
                        rs.getString("override_scope") == null ? null
                                : OverrideLevel.valueOf(rs.getString("override_scope")),
                        rs.getString("description_vi"), rs.getString("description_en")))
                .list().stream()
                .collect(java.util.stream.Collectors.toMap(ParamDefinition::key, d -> d, (a, b) -> a,
                        java.util.LinkedHashMap::new));
    }

    /** The full effective history of {@code key} in {@code packId}, oldest first. */
    public List<DatedValue> values(UUID packId, String key) {
        return db.jdbc().sql("""
                        select v.id, v.valid_from, v.valid_to, v.value_num, v.value_text, v.value_json::text as value_json,
                               v.legal_ref, d.scalar_type
                          from saas.legal_param_value v
                          join saas.legal_param_definition d on d.param_key = v.param_key
                         where v.pack_id = :p and v.param_key = :k
                         order by v.valid_from""")
                .param("p", packId).param("k", key)
                .query((rs, n) -> new DatedValue(rs.getObject("id", UUID.class),
                        rs.getObject("valid_from", LocalDate.class), rs.getObject("valid_to", LocalDate.class),
                        LegalJson.decode(rs, rs.getString("scalar_type")), rs.getString("legal_ref")))
                .list();
    }

    /** The keys {@code packId} defines on {@code asOf}. */
    public List<String> keysOn(UUID packId, LocalDate asOf) {
        return db.jdbc().sql("""
                        select distinct param_key from saas.legal_param_value
                         where pack_id = :p and valid_during @> :d order by param_key""")
                .param("p", packId).param("d", asOf).query(String.class).list();
    }

    /** One row of a large MAP value ({@code saas.legal_param_table_row}). */
    public Optional<Object> mapRow(UUID valueId, String rowKey) {
        return db.jdbc().sql("""
                        select row_value::text from saas.legal_param_table_row where value_id = :v and row_key = :r""")
                .param("v", valueId).param("r", rowKey).query(String.class).optional().map(LegalJson::parse);
    }

    /** Number of rows of a large MAP value (0 when the map is held inline in {@code value_json}). */
    public int mapRowCount(UUID valueId) {
        return db.jdbc().sql("select count(*) from saas.legal_param_table_row where value_id = :v")
                .param("v", valueId).query(Integer.class).single();
    }

    private static LegalPack pack(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        java.sql.Timestamp published = rs.getTimestamp("published_at");
        return new LegalPack(rs.getObject("id", UUID.class), rs.getString("pack_code"), rs.getLong("pack_version"),
                rs.getString("title"), rs.getString("status"), rs.getString("legal_references"),
                published == null ? null : published.toInstant());
    }
}
