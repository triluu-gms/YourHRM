package vn.yourhrm.payroll.internal.infra.siretro;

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

/**
 * SQL of {@code pay.si_retro_adjustment} (BR-PAY-048) and the detection of restated past SI months in
 * {@code pay.si_contribution}. Runs inside the caller's Payroll transaction; rows are row-audited by the database.
 */
@Component
public class SiRetroStore {

    /** A row as stored. */
    public record Adjustment(UUID id, UUID legalEntityId, UUID employmentId, UUID personId, LocalDate originMonth,
            String insuranceType, String cause, UUID oldContributionId, UUID newContributionId, BigDecimal oldBasis,
            BigDecimal newBasis, BigDecimal eeDelta, BigDecimal erDelta, LocalDate dueDate, LocalDate interestAsOf,
            Integer lateDays, BigDecimal interestRate, BigDecimal interestAmount, LocalDate declarationMonth,
            UUID declaredDeclarationId, String status, String note, int version) {
    }

    /** A past month's SI row superseded after the month (a retro recalculation not recorded yet). */
    public record Candidate(UUID newId, UUID oldId, UUID employmentId, UUID personId, UUID legalEntityId,
            LocalDate month, String insuranceType, BigDecimal oldBasis, BigDecimal newBasis, BigDecimal eeDelta,
            BigDecimal erDelta) {
    }

    private final PayDb db;

    public SiRetroStore(PayDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID actor() {
        return TenantContext.current().userAccountId();
    }

    private static final String COLUMNS = """
            select id, legal_entity_id, employment_id, person_id, origin_month, insurance_type, cause,
                   old_contribution_id, new_contribution_id, old_basis_amount, new_basis_amount, ee_delta_amount,
                   er_delta_amount, due_date, interest_as_of, late_days, interest_rate, interest_amount,
                   declaration_month, declared_declaration_id, status, note, version
              from pay.si_retro_adjustment""";

    /**
     * Current SI rows of the legal entity's months before {@code beforeMonth} that replaced an earlier row of the same
     * month with other figures, after the month: posted by a later paying run (retro pay) or by a manual adjustment
     * made after the month. TU (trade union) is not declared to VSS and left out.
     */
    public List<Candidate> candidates(UUID legalEntityId, LocalDate beforeMonth) {
        return db.jdbc().sql("""
                        select n.id as new_id, o.id as old_id, n.employment_id, n.person_id, n.legal_entity_id,
                               n.contribution_month, n.insurance_type, o.basis_amount as old_basis,
                               n.basis_amount as new_basis,
                               coalesce(n.ee_amount, 0) - coalesce(o.ee_amount, 0) as ee_delta,
                               coalesce(n.er_amount, 0) - coalesce(o.er_amount, 0) as er_delta
                          from pay.si_contribution n
                          join pay.si_contribution o on o.tenant_id = n.tenant_id and o.superseded_by = n.id
                          left join pay.payroll_run r on r.tenant_id = n.tenant_id and r.id = n.run_id
                         where n.tenant_id = :t and n.legal_entity_id = :le and n.superseded_at is null
                           and n.insurance_type in ('SI', 'HI', 'UI', 'OA_OD') and n.contribution_month < :m
                           and ((n.source = 'RUN' and r.period_month > n.contribution_month)
                             or (n.source = 'ADJUSTMENT'
                                 and n.contribution_month < cast(date_trunc('month', n.created_at) as date)))
                           and (coalesce(n.ee_amount, 0) <> coalesce(o.ee_amount, 0)
                             or coalesce(n.er_amount, 0) <> coalesce(o.er_amount, 0)
                             or n.basis_amount is distinct from o.basis_amount)
                           and not exists (select 1 from pay.si_retro_adjustment a
                                            where a.tenant_id = n.tenant_id and a.new_contribution_id = n.id
                                              and a.insurance_type = n.insurance_type)
                         order by n.employment_id, n.contribution_month, n.insurance_type""")
                .param("t", tenant()).param("le", legalEntityId).param("m", beforeMonth.withDayOfMonth(1))
                .query((rs, n) -> new Candidate(rs.getObject("new_id", UUID.class), rs.getObject("old_id", UUID.class),
                        rs.getObject("employment_id", UUID.class), rs.getObject("person_id", UUID.class),
                        rs.getObject("legal_entity_id", UUID.class), rs.getObject("contribution_month", LocalDate.class),
                        rs.getString("insurance_type"), rs.getBigDecimal("old_basis"), rs.getBigDecimal("new_basis"),
                        rs.getBigDecimal("ee_delta"), rs.getBigDecimal("er_delta")))
                .list();
    }

    public UUID insert(Adjustment a) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into pay.si_retro_adjustment (tenant_id, id, legal_entity_id, employment_id, person_id,
                               origin_month, insurance_type, cause, old_contribution_id, new_contribution_id,
                               old_basis_amount, new_basis_amount, ee_delta_amount, er_delta_amount, due_date,
                               interest_as_of, late_days, interest_rate, interest_amount, declaration_month, status,
                               note, created_by, updated_by)
                        values (:t, :id, :le, :e, :p, :m, :type, :cause, :old, :new, :ob, :nb, :ee, :er, :due, :asof,
                                :days, :rate, :interest, :dm, :st, :note, :a, :a)""")
                .param("t", tenant()).param("id", id).param("le", a.legalEntityId()).param("e", a.employmentId())
                .param("p", a.personId()).param("m", a.originMonth().withDayOfMonth(1))
                .param("type", a.insuranceType()).param("cause", a.cause()).param("old", a.oldContributionId())
                .param("new", a.newContributionId()).param("ob", a.oldBasis()).param("nb", a.newBasis())
                .param("ee", a.eeDelta()).param("er", a.erDelta()).param("due", a.dueDate())
                .param("asof", a.interestAsOf()).param("days", a.lateDays()).param("rate", a.interestRate())
                .param("interest", a.interestAmount()).param("dm", a.declarationMonth().withDayOfMonth(1))
                .param("st", a.status()).param("note", a.note()).param("a", actor()).update();
        return id;
    }

    public Optional<Adjustment> find(UUID id, boolean lock) {
        return db.jdbc().sql(COLUMNS + " where tenant_id = :t and id = :id" + (lock ? " for update" : ""))
                .param("t", tenant()).param("id", id).query(SiRetroStore::row).optional();
    }

    public List<Adjustment> list(UUID legalEntityId, LocalDate declarationMonth, String status, UUID employmentId) {
        return db.jdbc().sql(COLUMNS + " " + """
                         where tenant_id = :t and legal_entity_id = :le
                           and (cast(:dm as date) is null or declaration_month = :dm)
                           and (cast(:st as text) is null or status = :st)
                           and (cast(:e as uuid) is null or employment_id = :e)
                         order by declaration_month desc, employment_id, origin_month, insurance_type""")
                .param("t", tenant()).param("le", legalEntityId)
                .param("dm", declarationMonth == null ? null : declarationMonth.withDayOfMonth(1))
                .param("st", status).param("e", employmentId).query(SiRetroStore::row).list();
    }

    /** CONFIRMED / DECLARED adjustments a D02-LT of the month lists. */
    public List<Adjustment> declarable(UUID legalEntityId, LocalDate month) {
        return db.jdbc().sql(COLUMNS + " " + """
                         where tenant_id = :t and legal_entity_id = :le and declaration_month = :m
                           and status in ('CONFIRMED', 'DECLARED')
                         order by employment_id, origin_month, insurance_type""")
                .param("t", tenant()).param("le", legalEntityId).param("m", month.withDayOfMonth(1))
                .query(SiRetroStore::row).list();
    }

    public void confirm(UUID id, LocalDate declarationMonth, UUID newContributionId) {
        db.jdbc().sql("""
                        update pay.si_retro_adjustment
                           set status = 'CONFIRMED', declaration_month = :dm,
                               new_contribution_id = coalesce(:new, new_contribution_id), updated_by = :a,
                               version = version + 1
                         where tenant_id = :t and id = :id and status = 'DETECTED'""")
                .param("dm", declarationMonth.withDayOfMonth(1)).param("new", newContributionId).param("a", actor())
                .param("t", tenant()).param("id", id).update();
    }

    public void dismiss(UUID id, String note) {
        db.jdbc().sql("""
                        update pay.si_retro_adjustment set status = 'DISMISSED', note = :note, updated_by = :a,
                               version = version + 1
                         where tenant_id = :t and id = :id and status in ('DETECTED', 'CONFIRMED')""")
                .param("note", note).param("a", actor()).param("t", tenant()).param("id", id).update();
    }

    /** CONFIRMED -> DECLARED for the month, once its D02-LT is exported. */
    public int markDeclared(UUID legalEntityId, LocalDate month, UUID declarationId) {
        return db.jdbc().sql("""
                        update pay.si_retro_adjustment set status = 'DECLARED', declared_declaration_id = :d,
                               updated_by = :a, version = version + 1
                         where tenant_id = :t and legal_entity_id = :le and declaration_month = :m
                           and status = 'CONFIRMED'""")
                .param("d", declarationId).param("a", actor()).param("t", tenant()).param("le", legalEntityId)
                .param("m", month.withDayOfMonth(1)).update();
    }

    private static Adjustment row(ResultSet rs, int n) throws SQLException {
        return new Adjustment(rs.getObject("id", UUID.class), rs.getObject("legal_entity_id", UUID.class),
                rs.getObject("employment_id", UUID.class), rs.getObject("person_id", UUID.class),
                rs.getObject("origin_month", LocalDate.class), rs.getString("insurance_type"), rs.getString("cause"),
                rs.getObject("old_contribution_id", UUID.class), rs.getObject("new_contribution_id", UUID.class),
                rs.getBigDecimal("old_basis_amount"), rs.getBigDecimal("new_basis_amount"),
                rs.getBigDecimal("ee_delta_amount"), rs.getBigDecimal("er_delta_amount"),
                rs.getObject("due_date", LocalDate.class), rs.getObject("interest_as_of", LocalDate.class),
                rs.getObject("late_days", Integer.class), rs.getBigDecimal("interest_rate"),
                rs.getBigDecimal("interest_amount"), rs.getObject("declaration_month", LocalDate.class),
                rs.getObject("declared_declaration_id", UUID.class), rs.getString("status"), rs.getString("note"),
                rs.getInt("version"));
    }
}
