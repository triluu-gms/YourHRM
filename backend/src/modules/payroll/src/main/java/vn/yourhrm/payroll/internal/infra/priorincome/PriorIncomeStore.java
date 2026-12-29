package vn.yourhrm.payroll.internal.infra.priorincome;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/** SQL of {@code pay.prior_employer_income} (BR-PAY-063). Runs inside the caller's Payroll transaction. */
@Component
public class PriorIncomeStore {

    public record Income(UUID id, UUID legalEntityId, UUID employmentId, UUID personId, int taxYear,
            String sourceKind, UUID sourceLegalEntityId, String sourceEmployerName, String sourceEmployerMst,
            LocalDate fromMonth, LocalDate toMonth, BigDecimal taxable, BigDecimal insurance, BigDecimal other,
            BigDecimal withheld, String certificateRef, String status, String cancelReason, String note,
            int version) {
    }

    private final PayDb db;

    public PriorIncomeStore(PayDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID actor() {
        return TenantContext.current().userAccountId();
    }

    private static final String COLUMNS = """
            select id, legal_entity_id, employment_id, person_id, tax_year, source_kind, source_legal_entity_id,
                   source_employer_name, source_employer_mst, from_month, to_month, taxable_income_amount,
                   insurance_amount, other_deduction_amount, pit_withheld_amount, certificate_ref, status,
                   cancel_reason, note, version
              from pay.prior_employer_income""";

    public UUID insert(Income i) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into pay.prior_employer_income (tenant_id, id, legal_entity_id, employment_id, person_id,
                               tax_year, source_kind, source_legal_entity_id, source_employer_name,
                               source_employer_mst, from_month, to_month, taxable_income_amount, insurance_amount,
                               other_deduction_amount, pit_withheld_amount, certificate_ref, note, created_by,
                               updated_by)
                        values (:t, :id, :le, :e, :p, :y, :k, :sle, :sn, :smst, :f, :to, :tax, :ins, :oth, :wh, :cert,
                                :note, :u, :u)""")
                .param("t", tenant()).param("id", id).param("le", i.legalEntityId()).param("e", i.employmentId())
                .param("p", i.personId()).param("y", i.taxYear()).param("k", i.sourceKind())
                .param("sle", i.sourceLegalEntityId()).param("sn", i.sourceEmployerName())
                .param("smst", i.sourceEmployerMst()).param("f", i.fromMonth().withDayOfMonth(1))
                .param("to", i.toMonth().withDayOfMonth(1)).param("tax", i.taxable()).param("ins", i.insurance())
                .param("oth", i.other()).param("wh", i.withheld()).param("cert", i.certificateRef())
                .param("note", i.note()).param("u", actor()).update();
        return id;
    }

    public Optional<Income> find(UUID id, boolean lock) {
        return db.jdbc().sql(COLUMNS + " where tenant_id = :t and id = :id" + (lock ? " for update" : ""))
                .param("t", tenant()).param("id", id).query(PriorIncomeStore::row).optional();
    }

    public List<Income> list(UUID legalEntityId, Integer taxYear, UUID employmentId) {
        return db.jdbc().sql(COLUMNS + " " + """
                         where tenant_id = :t and legal_entity_id = :le
                           and (cast(:y as smallint) is null or tax_year = :y)
                           and (cast(:e as uuid) is null or employment_id = :e)
                         order by tax_year desc, employment_id, from_month""")
                .param("t", tenant()).param("le", legalEntityId).param("y", taxYear).param("e", employmentId)
                .query(PriorIncomeStore::row).list();
    }

    /** ACTIVE records of an employment's tax year. */
    public List<Income> active(UUID employmentId, int taxYear) {
        return db.jdbc().sql(COLUMNS + " " + """
                         where tenant_id = :t and employment_id = :e and tax_year = :y and status = 'ACTIVE'
                         order by from_month""")
                .param("t", tenant()).param("e", employmentId).param("y", taxYear).query(PriorIncomeStore::row)
                .list();
    }

    public void cancel(UUID id, String reason) {
        db.jdbc().sql("""
                        update pay.prior_employer_income set status = 'CANCELLED', cancel_reason = :r, updated_by = :u,
                               version = version + 1
                         where tenant_id = :t and id = :id and status = 'ACTIVE'""")
                .param("r", reason).param("u", actor()).param("t", tenant()).param("id", id).update();
    }

    private static Income row(ResultSet rs, int n) throws SQLException {
        return new Income(rs.getObject("id", UUID.class), rs.getObject("legal_entity_id", UUID.class),
                rs.getObject("employment_id", UUID.class), rs.getObject("person_id", UUID.class),
                rs.getInt("tax_year"), rs.getString("source_kind"), rs.getObject("source_legal_entity_id", UUID.class),
                rs.getString("source_employer_name"), rs.getString("source_employer_mst"),
                rs.getObject("from_month", LocalDate.class), rs.getObject("to_month", LocalDate.class),
                rs.getBigDecimal("taxable_income_amount"), rs.getBigDecimal("insurance_amount"),
                rs.getBigDecimal("other_deduction_amount"), rs.getBigDecimal("pit_withheld_amount"),
                rs.getString("certificate_ref"), rs.getString("status"), rs.getString("cancel_reason"),
                rs.getString("note"), rs.getInt("version"));
    }
}
