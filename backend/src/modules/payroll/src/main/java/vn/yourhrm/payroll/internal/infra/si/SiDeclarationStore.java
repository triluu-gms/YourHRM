package vn.yourhrm.payroll.internal.infra.si;

import java.math.BigDecimal;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * SQL of {@code pay.si_declaration} / {@code pay.si_declaration_line} (BR-PAY-047): the VSS files D02-LT and TK1-TS of
 * a legal entity's month, and the C12-TS notice kept on the D02-LT row for reconciliation. Runs inside the caller's
 * Payroll transaction; declarations are row-audited by the database.
 */
@Component
public class SiDeclarationStore {

    public record Declaration(UUID id, UUID legalEntityId, String siUnitCode, LocalDate month, String formCode,
            String formVersion, int seqNo, String status, int lineCount, String fileSha256, Instant exportedAt,
            Instant c12ReconciledAt, String c12Json, int version) {
    }

    public record Line(UUID id, int lineNo, UUID employmentId, UUID personId, String changeType, String planCode,
            LocalDate fromMonth, LocalDate toMonth, BigDecimal oldBasis, BigDecimal newBasis,
            List<String> insuranceTypes, String reasonCode) {
    }

    private final PayDb db;

    public SiDeclarationStore(PayDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID actor() {
        return TenantContext.current().userAccountId();
    }

    private static final String COLUMNS = """
            select id, legal_entity_id, si_unit_code, declaration_month, form_code, form_version, seq_no, status,
                   line_count, file_sha256, exported_at, c12_reconciled_at, c12_differences::text as c12, version
              from pay.si_declaration""";

    /** The latest declaration of the form for the month (highest sequence), locked. */
    public Optional<Declaration> latest(UUID legalEntityId, LocalDate month, String formCode) {
        return db.jdbc().sql(COLUMNS + " " + """
                         where tenant_id = :t and legal_entity_id = :le and declaration_month = :m and form_code = :f
                           and status <> 'CANCELLED'
                         order by seq_no desc limit 1 for update""")
                .param("t", tenant()).param("le", legalEntityId).param("m", month).param("f", formCode)
                .query(SiDeclarationStore::declaration).optional();
    }

    /** The latest declaration of the form for the month, not locked (reads). */
    public Optional<Declaration> latestForRead(UUID legalEntityId, LocalDate month, String formCode) {
        return db.jdbc().sql(COLUMNS + " " + """
                         where tenant_id = :t and legal_entity_id = :le and declaration_month = :m and form_code = :f
                           and status <> 'CANCELLED'
                         order by seq_no desc limit 1""")
                .param("t", tenant()).param("le", legalEntityId).param("m", month).param("f", formCode)
                .query(SiDeclarationStore::declaration).optional();
    }

    public Optional<Declaration> declaration(UUID id) {
        return db.jdbc().sql(COLUMNS + " where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", id).query(SiDeclarationStore::declaration).optional();
    }

    public List<Declaration> declarations(UUID legalEntityId, LocalDate month) {
        return db.jdbc().sql(COLUMNS + " " + """
                         where tenant_id = :t and legal_entity_id = :le
                           and (cast(:m as date) is null or declaration_month = :m)
                         order by declaration_month desc, form_code, seq_no desc""")
                .param("t", tenant()).param("le", legalEntityId).param("m", month)
                .query(SiDeclarationStore::declaration).list();
    }

    public int nextSeq(UUID legalEntityId, LocalDate month, String formCode) {
        return db.jdbc().sql("""
                        select coalesce(max(seq_no), 0) + 1 from pay.si_declaration
                         where tenant_id = :t and legal_entity_id = :le and declaration_month = :m and form_code = :f""")
                .param("t", tenant()).param("le", legalEntityId).param("m", month).param("f", formCode)
                .query(Integer.class).single();
    }

    public UUID insert(UUID legalEntityId, String siUnitCode, LocalDate month, String formCode, String formVersion,
            int seq, String status) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into pay.si_declaration (tenant_id, id, legal_entity_id, si_unit_code, declaration_month,
                               form_code, form_version, seq_no, status, created_by, updated_by)
                        values (:t, :id, :le, :unit, :m, :f, :v, :seq, :st, :a, :a)""")
                .param("t", tenant()).param("id", id).param("le", legalEntityId).param("unit", siUnitCode)
                .param("m", month).param("f", formCode).param("v", formVersion).param("seq", seq)
                .param("st", status).param("a", actor())
                .update();
        return id;
    }

    public void replaceLines(UUID declarationId, List<Line> lines, String formVersion, String siUnitCode) {
        db.jdbc().sql("delete from pay.si_declaration_line where tenant_id = :t and declaration_id = :d")
                .param("t", tenant()).param("d", declarationId).update();
        for (Line l : lines) {
            db.jdbc().sql("""
                            insert into pay.si_declaration_line (tenant_id, declaration_id, line_no, employment_id,
                                   person_id, change_type, plan_code, from_month, to_month, old_basis_amount,
                                   new_basis_amount, insurance_types, reason_code, created_by)
                            values (:t, :d, :no, :e, :p, :ct, :plan, :from, :to, :old, :new,
                                    cast(:types as text[]), :reason, :a)""")
                    .param("t", tenant()).param("d", declarationId).param("no", l.lineNo())
                    .param("e", l.employmentId()).param("p", l.personId()).param("ct", l.changeType())
                    .param("plan", l.planCode()).param("from", l.fromMonth()).param("to", l.toMonth())
                    .param("old", l.oldBasis()).param("new", l.newBasis())
                    .param("types", "{" + String.join(",", l.insuranceTypes()) + "}").param("reason", l.reasonCode())
                    .param("a", actor())
                    .update();
        }
        db.jdbc().sql("""
                        update pay.si_declaration
                           set line_count = :n, status = 'GENERATED', form_version = :v, si_unit_code = :unit,
                               updated_by = :a, version = version + 1
                         where tenant_id = :t and id = :d""")
                .param("n", lines.size()).param("v", formVersion).param("unit", siUnitCode).param("a", actor())
                .param("t", tenant()).param("d", declarationId).update();
    }

    public List<Line> lines(UUID declarationId) {
        return db.jdbc().sql("""
                        select id, line_no, employment_id, person_id, change_type, plan_code, from_month, to_month,
                               old_basis_amount, new_basis_amount, insurance_types, reason_code
                          from pay.si_declaration_line where tenant_id = :t and declaration_id = :d order by line_no""")
                .param("t", tenant()).param("d", declarationId)
                .query((rs, n) -> new Line(rs.getObject(1, UUID.class), rs.getInt(2), rs.getObject(3, UUID.class),
                        rs.getObject(4, UUID.class), rs.getString(5), rs.getString(6),
                        rs.getObject(7, LocalDate.class), rs.getObject(8, LocalDate.class), rs.getBigDecimal(9),
                        rs.getBigDecimal(10), types(rs.getArray(11)), rs.getString(12)))
                .list();
    }

    public void markExported(UUID id, String sha256) {
        db.jdbc().sql("""
                        update pay.si_declaration
                           set status = 'EXPORTED', exported_at = now(), exported_by = :a, file_sha256 = :sha,
                               updated_by = :a, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("a", actor()).param("sha", sha256).param("t", tenant()).param("id", id).update();
    }

    public void saveC12(UUID id, String json) {
        db.jdbc().sql("""
                        update pay.si_declaration
                           set c12_differences = cast(:j as jsonb), c12_reconciled_at = now(), updated_by = :a,
                               version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("j", json).param("a", actor()).param("t", tenant()).param("id", id).update();
    }

    private static List<String> types(Array a) throws SQLException {
        return a == null ? List.of() : List.of((String[]) a.getArray());
    }

    private static Declaration declaration(ResultSet rs, int n) throws SQLException {
        OffsetDateTime exported = rs.getObject("exported_at", OffsetDateTime.class);
        OffsetDateTime c12 = rs.getObject("c12_reconciled_at", OffsetDateTime.class);
        return new Declaration(rs.getObject("id", UUID.class), rs.getObject("legal_entity_id", UUID.class),
                rs.getString("si_unit_code"), rs.getObject("declaration_month", LocalDate.class),
                rs.getString("form_code"), rs.getString("form_version"), rs.getInt("seq_no"), rs.getString("status"),
                rs.getInt("line_count"), rs.getString("file_sha256"), exported == null ? null : exported.toInstant(),
                c12 == null ? null : c12.toInstant(), rs.getString("c12"), rs.getInt("version"));
    }
}
