package vn.yourhrm.saas.internal.infra.billing;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.shared.common.id.Ids;

/** {@code saas.einvoice_series}: template and series of the vendor per seller and year (D-dev1-10). */
@Repository
public class EInvoiceSeriesStore {

    public record SeriesRow(UUID id, String sellerTaxCode, int year, String templateNo, String series,
            boolean withTaxAuthorityCode, String provider, boolean active) {
    }

    private static final String COLS = """
            id, seller_tax_code, year, template_no, series, with_tax_authority_code, provider, is_active
              from saas.einvoice_series""";

    private final PlatformDb db;

    public EInvoiceSeriesStore(PlatformDb db) {
        this.db = db;
    }

    public Optional<SeriesRow> active(String sellerTaxCode, int year) {
        return db.jdbc().sql("select " + COLS + " where seller_tax_code = :s and year = :y and is_active")
                .param("s", sellerTaxCode).param("y", year).query(EInvoiceSeriesStore::row).optional();
    }

    public List<SeriesRow> list() {
        return db.jdbc().sql("select " + COLS + " order by year desc, seller_tax_code").query(EInvoiceSeriesStore::row)
                .list();
    }

    /** Replaces the active series of (seller, year). */
    public UUID save(SeriesRow r, UUID by) {
        db.jdbc().sql("update saas.einvoice_series set is_active = false where seller_tax_code = :s and year = :y "
                + "and is_active").param("s", r.sellerTaxCode()).param("y", r.year()).update();
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into saas.einvoice_series (id, seller_tax_code, year, template_no, series,
                               with_tax_authority_code, provider, created_by)
                        values (:id, :s, :y, :tpl, :ser, :cqt, :p, :by)""")
                .param("id", id).param("s", r.sellerTaxCode()).param("y", r.year()).param("tpl", r.templateNo())
                .param("ser", r.series()).param("cqt", r.withTaxAuthorityCode()).param("p", r.provider())
                .param("by", by).update();
        return id;
    }

    private static SeriesRow row(ResultSet rs, int n) throws SQLException {
        return new SeriesRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getInt(3), rs.getString(4),
                rs.getString(5), rs.getBoolean(6), rs.getString(7), rs.getBoolean(8));
    }
}
