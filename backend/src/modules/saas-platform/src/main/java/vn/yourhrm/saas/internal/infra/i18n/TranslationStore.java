package vn.yourhrm.saas.internal.infra.i18n;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import vn.yourhrm.saas.internal.infra.PlatformDb;

/** Reviewed vi/en texts ({@code saas.translation_entry}, global), written by operators. */
@Repository
public class TranslationStore {

    public record Reviewed(String key, String vi, String en, Instant reviewedAt, UUID reviewedBy, String importRef) {
    }

    private final PlatformDb db;

    public TranslationStore(PlatformDb db) {
        this.db = db;
    }

    public List<Reviewed> of(String module) {
        return db.jdbc().sql("""
                        select msg_key, text_vi, text_en, reviewed_at, reviewed_by, import_ref
                          from saas.translation_entry where module_code = :m order by msg_key""")
                .param("m", module)
                .query((rs, n) -> new Reviewed(rs.getString(1), rs.getString(2), rs.getString(3),
                        rs.getTimestamp(4).toInstant(), rs.getObject(5, UUID.class), rs.getString(6)))
                .list();
    }

    public void upsert(String module, String key, String vi, String en, UUID operator, String importRef) {
        db.jdbc().sql("""
                        insert into saas.translation_entry (module_code, msg_key, text_vi, text_en, reviewed_by, import_ref)
                        values (:m, :k, :vi, :en, :op, :ref)
                        on conflict (module_code, msg_key) do update set text_vi = excluded.text_vi,
                               text_en = excluded.text_en, reviewed_at = now(), reviewed_by = excluded.reviewed_by,
                               import_ref = excluded.import_ref""")
                .param("m", module).param("k", key).param("vi", vi).param("en", en).param("op", operator)
                .param("ref", importRef).update();
    }
}
