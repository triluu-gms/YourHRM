package vn.yourhrm.saas.internal.infra.reporting;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import vn.yourhrm.saas.api.StatutoryTemplates.Field;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.saas.internal.infra.reporting.TemplateRows.TemplateRow;

/**
 * Statutory template authoring as the back-office role {@code yhrm_platform} (US-SAAS-050). The database guard
 * ({@code saas.tg_statutory_template_guard}) refuses content changes once a version is approved and keeps one
 * PUBLISHED version per form and date (exclusion constraint).
 */
@Repository
public class StatutoryTemplateAuthoringStore {

    /** The content of a draft. */
    public record Content(String formCode, String templateVersion, String ownerModule, String titleVi,
            String titleEn, String outputFormat, LocalDate validFrom, LocalDate validTo, List<Field> fields,
            String xsd, Object legalReferences) {
    }

    private final PlatformDb db;

    public StatutoryTemplateAuthoringStore(PlatformDb db) {
        this.db = db;
    }

    public List<TemplateRow> list(String formCode) {
        return db.jdbc().sql("select " + TemplateRows.COLUMNS + " from saas.statutory_template"
                        + " where cast(:f as text) is null or form_code = :f order by form_code, valid_from desc,"
                        + " created_at desc")
                .param("f", formCode).query(TemplateRows::map).list();
    }

    public Optional<TemplateRow> find(UUID id, boolean lock) {
        return db.jdbc().sql("select " + TemplateRows.COLUMNS + " from saas.statutory_template where id = :id"
                        + (lock ? " for update" : ""))
                .param("id", id).query(TemplateRows::map).optional();
    }

    /** PUBLISHED versions of {@code formCode} overlapping [from, to), locked. */
    public List<TemplateRow> publishedOverlapping(String formCode, LocalDate from, LocalDate to) {
        return db.jdbc().sql("select " + TemplateRows.COLUMNS + " from saas.statutory_template"
                        + " where form_code = :f and status = 'PUBLISHED'"
                        + " and valid_during && daterange(cast(:a as date), cast(:b as date), '[)') for update")
                .param("f", formCode).param("a", from).param("b", to).query(TemplateRows::map).list();
    }

    public boolean versionExists(String formCode, String templateVersion) {
        return db.jdbc().sql("select exists (select 1 from saas.statutory_template where form_code = :f"
                        + " and template_version = :v)")
                .param("f", formCode).param("v", templateVersion).query(Boolean.class).single();
    }

    public UUID insert(Content c, UUID operator) {
        return db.jdbc().sql("""
                        insert into saas.statutory_template (form_code, template_version, owner_module, title_vi,
                               title_en, output_format, valid_from, valid_to, field_mapping, xsd_text,
                               legal_references, created_by)
                        values (:f, :v, :m, :tvi, :ten, :fmt, :from, :to, cast(:fields as jsonb), :xsd,
                                cast(:refs as jsonb), :op)
                        returning id""")
                .param("f", c.formCode()).param("v", c.templateVersion()).param("m", c.ownerModule())
                .param("tvi", c.titleVi()).param("ten", c.titleEn()).param("fmt", c.outputFormat())
                .param("from", c.validFrom()).param("to", c.validTo()).param("fields", TemplateRows.write(c.fields()))
                .param("xsd", c.xsd()).param("refs", TemplateRows.write(c.legalReferences())).param("op", operator)
                .query(UUID.class).single();
    }

    public void update(UUID id, Content c) {
        db.jdbc().sql("""
                        update saas.statutory_template set template_version = :v, owner_module = :m, title_vi = :tvi,
                               title_en = :ten, output_format = :fmt, valid_from = :from, valid_to = :to,
                               field_mapping = cast(:fields as jsonb), xsd_text = :xsd,
                               legal_references = cast(:refs as jsonb), updated_at = now(), version = version + 1
                         where id = :id""")
                .param("v", c.templateVersion()).param("m", c.ownerModule()).param("tvi", c.titleVi())
                .param("ten", c.titleEn()).param("fmt", c.outputFormat()).param("from", c.validFrom())
                .param("to", c.validTo()).param("fields", TemplateRows.write(c.fields())).param("xsd", c.xsd())
                .param("refs", TemplateRows.write(c.legalReferences())).param("id", id).update();
    }

    public void delete(UUID id) {
        db.jdbc().sql("delete from saas.statutory_template where id = :id").param("id", id).update();
    }

    public void approve(UUID id, UUID operator) {
        db.jdbc().sql("""
                        update saas.statutory_template set status = 'APPROVED', approved_by = :op, approved_at = now(),
                               updated_at = now(), version = version + 1 where id = :id""")
                .param("op", operator).param("id", id).update();
    }

    public void returnToDraft(UUID id) {
        db.jdbc().sql("""
                        update saas.statutory_template set status = 'DRAFT', approved_by = null, approved_at = null,
                               updated_at = now(), version = version + 1 where id = :id""")
                .param("id", id).update();
    }

    public void publish(UUID id, UUID operator, String sha256) {
        db.jdbc().sql("""
                        update saas.statutory_template set status = 'PUBLISHED', published_by = :op,
                               published_at = now(), content_sha256 = :sha, updated_at = now(), version = version + 1
                         where id = :id""")
                .param("op", operator).param("sha", sha256).param("id", id).update();
    }

    public void close(UUID id, LocalDate validTo) {
        db.jdbc().sql("""
                        update saas.statutory_template set valid_to = :to, updated_at = now(), version = version + 1
                         where id = :id""")
                .param("to", validTo).param("id", id).update();
    }

    public void setStatus(UUID id, String status) {
        db.jdbc().sql("""
                        update saas.statutory_template set status = :s, updated_at = now(), version = version + 1
                         where id = :id""")
                .param("s", status).param("id", id).update();
    }
}
