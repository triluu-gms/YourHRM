package vn.yourhrm.saas.internal.infra.reporting;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Repository;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.saas.internal.infra.reporting.TemplateRows.TemplateRow;

/**
 * Runtime read side of the statutory templates (role {@code yhrm_app_saas}): only PUBLISHED versions are served to
 * tenants and modules (a SUPERSEDED or WITHDRAWN version is history, a DRAFT / APPROVED one is not law yet).
 */
@Repository
public class StatutoryTemplateStore {

    private final SaasDb db;

    public StatutoryTemplateStore(SaasDb db) {
        this.db = db;
    }

    /** The PUBLISHED version of {@code formCode} in force on {@code date}. */
    public Optional<TemplateRow> inForce(String formCode, LocalDate date) {
        return db.jdbc().sql("select " + TemplateRows.COLUMNS + " from saas.statutory_template"
                        + " where form_code = :f and status = 'PUBLISHED' and valid_during @> cast(:d as date)")
                .param("f", formCode).param("d", date).query(TemplateRows::map).optional();
    }

    /** Published versions, of one form or all, newest first. */
    public List<TemplateRow> published(String formCode) {
        return db.jdbc().sql("select " + TemplateRows.COLUMNS + " from saas.statutory_template"
                        + " where status = 'PUBLISHED' and (cast(:f as text) is null or form_code = :f)"
                        + " order by form_code, valid_from desc")
                .param("f", formCode).query(TemplateRows::map).list();
    }
}
