package vn.yourhrm.attendance.internal.infra.policy;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.attendance.internal.infra.AttDb;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * {@code att.ot_agreement}: the collective overtime agreement of a legal entity (D-ta-dev3-04, Dev3 ta-p2-r2), Pattern A,
 * one per legal entity on a date.
 */
@Component
public class OtAgreementStore {

    public record AgreementRow(UUID id, UUID legalEntityId, String referenceNo, UUID documentId, LocalDate validFrom,
            LocalDate validTo, String note, int version) {

        public boolean covers(LocalDate d) {
            return !d.isBefore(validFrom) && (validTo == null || d.isBefore(validTo));
        }
    }

    private static final String COLUMNS = """
            select id, legal_entity_id, reference_no, document_id, valid_from, valid_to, note, version
              from att.ot_agreement""";

    private final AttDb db;

    public OtAgreementStore(AttDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID actor() {
        return TenantContext.current().userAccountId();
    }

    public UUID insert(UUID legalEntityId, String referenceNo, UUID documentId, LocalDate validFrom,
            LocalDate validTo, String note) {
        return db.jdbc().sql("""
                        insert into att.ot_agreement (tenant_id, legal_entity_id, reference_no, document_id,
                               valid_from, valid_to, note, created_by, updated_by)
                        values (:t, :le, :ref, :doc, :f, :to, :note, :a, :a) returning id""")
                .param("t", tenant()).param("le", legalEntityId).param("ref", referenceNo).param("doc", documentId)
                .param("f", validFrom).param("to", validTo).param("note", note).param("a", actor())
                .query(UUID.class).single();
    }

    /** Ends the agreement on {@code validTo} (exclusive), optimistic on {@code version}. */
    public boolean end(UUID id, int version, LocalDate validTo) {
        return db.jdbc().sql("""
                        update att.ot_agreement set valid_to = :to, version = version + 1, updated_by = :a
                         where tenant_id = :t and id = :id and version = :v""")
                .param("t", tenant()).param("id", id).param("v", version).param("to", validTo)
                .param("a", actor()).update() == 1;
    }

    public Optional<AgreementRow> find(UUID id) {
        return db.jdbc().sql(COLUMNS + " where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", id).query(OtAgreementStore::row).optional();
    }

    public List<AgreementRow> ofLegalEntity(UUID legalEntityId) {
        return db.jdbc().sql(COLUMNS + " where tenant_id = :t and legal_entity_id = :le order by valid_from")
                .param("t", tenant()).param("le", legalEntityId).query(OtAgreementStore::row).list();
    }

    /** The agreement of the legal entity in force on {@code date}. */
    public Optional<AgreementRow> inForce(UUID legalEntityId, LocalDate date) {
        return db.jdbc().sql(COLUMNS + " " + """
                         where tenant_id = :t and legal_entity_id = :le and valid_during @> cast(:d as date)""")
                .param("t", tenant()).param("le", legalEntityId).param("d", date).query(OtAgreementStore::row)
                .optional();
    }

    private static AgreementRow row(ResultSet rs, int n) throws SQLException {
        return new AgreementRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                rs.getObject(4, UUID.class), rs.getObject(5, LocalDate.class), rs.getObject(6, LocalDate.class),
                rs.getString(7), rs.getInt(8));
    }
}
