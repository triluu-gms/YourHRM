package vn.yourhrm.saas.internal.infra.formlayout;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.saas.internal.infra.SaasDb;

/** {@code saas.form_layout_version} (BR-SAAS-028), inside the caller's SaaS transaction (tenant context, RLS). */
@Component
public class FormLayoutStore {

    public record Version(String formKey, int version, String status, String layout, String note,
            Integer revertedFrom, Instant createdAt, UUID createdBy, Instant publishedAt, UUID publishedBy) {
    }

    /** One customised form: its published and draft version numbers. */
    public record FormSummary(String formKey, Integer published, Integer draft, int versions, Instant lastChange) {
    }

    private static final String COLUMNS = """
            form_key, version, status, layout::text, note, reverted_from, created_at, created_by, published_at,
            published_by""";

    private final SaasDb db;

    public FormLayoutStore(SaasDb db) {
        this.db = db;
    }

    /** Serialises changes of one form (version numbers, the one-draft / one-published rule). */
    public void lock(UUID tenant, String formKey) {
        db.jdbc().sql("select pg_advisory_xact_lock(hashtextextended(:k, 2028))")
                .param("k", tenant + ":" + formKey).query(Object.class).optional();
    }

    public Optional<Version> published(UUID tenant, String formKey) {
        return one(tenant, formKey, "status = 'PUBLISHED'");
    }

    public Optional<Version> draft(UUID tenant, String formKey) {
        return one(tenant, formKey, "status = 'DRAFT'");
    }

    public Optional<Version> version(UUID tenant, String formKey, int version) {
        return db.jdbc().sql("select " + COLUMNS + " from saas.form_layout_version"
                        + " where tenant_id = :t and form_key = :k and version = :v")
                .param("t", tenant).param("k", formKey).param("v", version)
                .query(FormLayoutStore::row).optional();
    }

    public List<Version> versions(UUID tenant, String formKey) {
        return db.jdbc().sql("select " + COLUMNS + " from saas.form_layout_version"
                        + " where tenant_id = :t and form_key = :k order by version desc")
                .param("t", tenant).param("k", formKey).query(FormLayoutStore::row).list();
    }

    public List<FormSummary> forms(UUID tenant) {
        return db.jdbc().sql("""
                        select form_key,
                               max(version) filter (where status = 'PUBLISHED'),
                               max(version) filter (where status = 'DRAFT'),
                               count(*), max(coalesce(published_at, created_at))
                          from saas.form_layout_version where tenant_id = :t
                         group by form_key order by form_key""")
                .param("t", tenant)
                .query((rs, n) -> new FormSummary(rs.getString(1), (Integer) rs.getObject(2),
                        (Integer) rs.getObject(3), rs.getInt(4), rs.getTimestamp(5).toInstant()))
                .list();
    }

    public int nextVersion(UUID tenant, String formKey) {
        return db.jdbc().sql("""
                        select coalesce(max(version), 0) + 1 from saas.form_layout_version
                         where tenant_id = :t and form_key = :k""")
                .param("t", tenant).param("k", formKey).query(Integer.class).single();
    }

    public void insertDraft(UUID tenant, String formKey, int version, String layout, String note, UUID actor) {
        db.jdbc().sql("""
                        insert into saas.form_layout_version (tenant_id, form_key, version, status, layout, note,
                               created_by)
                        values (:t, :k, :v, 'DRAFT', cast(:l as jsonb), :n, :a)""")
                .param("t", tenant).param("k", formKey).param("v", version).param("l", layout).param("n", note)
                .param("a", actor).update();
    }

    public void updateDraft(UUID tenant, String formKey, String layout, String note, UUID actor) {
        db.jdbc().sql("""
                        update saas.form_layout_version set layout = cast(:l as jsonb), note = :n, created_by = :a,
                               created_at = now()
                         where tenant_id = :t and form_key = :k and status = 'DRAFT'""")
                .param("t", tenant).param("k", formKey).param("l", layout).param("n", note).param("a", actor)
                .update();
    }

    public boolean deleteDraft(UUID tenant, String formKey) {
        return db.jdbc().sql("""
                        delete from saas.form_layout_version
                         where tenant_id = :t and form_key = :k and status = 'DRAFT'""")
                .param("t", tenant).param("k", formKey).update() > 0;
    }

    public void supersedePublished(UUID tenant, String formKey) {
        db.jdbc().sql("""
                        update saas.form_layout_version set status = 'SUPERSEDED'
                         where tenant_id = :t and form_key = :k and status = 'PUBLISHED'""")
                .param("t", tenant).param("k", formKey).update();
    }

    /** The draft becomes {@code version} (a revert made while it was open took a later number). */
    public void publishDraft(UUID tenant, String formKey, int version, UUID actor) {
        db.jdbc().sql("""
                        update saas.form_layout_version set status = 'PUBLISHED', published_at = now(),
                               published_by = :a, version = :v
                         where tenant_id = :t and form_key = :k and status = 'DRAFT'""")
                .param("t", tenant).param("k", formKey).param("a", actor).param("v", version).update();
    }

    public void insertPublished(UUID tenant, String formKey, int version, String layout, String note,
            Integer revertedFrom, UUID actor) {
        db.jdbc().sql("""
                        insert into saas.form_layout_version (tenant_id, form_key, version, status, layout, note,
                               reverted_from, created_by, published_at, published_by)
                        values (:t, :k, :v, 'PUBLISHED', cast(:l as jsonb), :n, :r, :a, now(), :a)""")
                .param("t", tenant).param("k", formKey).param("v", version).param("l", layout).param("n", note)
                .param("r", revertedFrom).param("a", actor).update();
    }

    private Optional<Version> one(UUID tenant, String formKey, String where) {
        return db.jdbc().sql("select " + COLUMNS + " from saas.form_layout_version"
                        + " where tenant_id = :t and form_key = :k and " + where)
                .param("t", tenant).param("k", formKey).query(FormLayoutStore::row).optional();
    }

    private static Version row(ResultSet rs, int n) throws SQLException {
        Timestamp p = rs.getTimestamp(9);
        return new Version(rs.getString(1), rs.getInt(2), rs.getString(3), rs.getString(4), rs.getString(5),
                (Integer) rs.getObject(6), rs.getTimestamp(7).toInstant(), rs.getObject(8, UUID.class),
                p == null ? null : p.toInstant(), rs.getObject(10, UUID.class));
    }
}
