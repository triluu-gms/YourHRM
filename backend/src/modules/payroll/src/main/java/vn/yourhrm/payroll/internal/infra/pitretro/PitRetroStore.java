package vn.yourhrm.payroll.internal.infra.pitretro;

import java.math.BigDecimal;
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
import vn.yourhrm.payroll.internal.infra.pit.PitStore;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/** SQL of {@code pay.pit_retro_setting} / {@code pay.pit_retro_recalc} (BR-PAY-064). */
@Component
public class PitRetroStore {

    public record Setting(UUID id, UUID legalEntityId, String mode, LocalDate effectiveFrom, String note,
            Instant createdAt) {
    }

    public record Recalc(UUID id, UUID runId, String runStatus, UUID retroCaseId, UUID employmentId, UUID personId,
            UUID legalEntityId, LocalDate originMonth, LocalDate paymentMonth, String residency, BigDecimal baseTaxable,
            BigDecimal taxableDelta, BigDecimal originalTax, BigDecimal recalculatedTax, BigDecimal taxDelta) {
    }

    private final PayDb db;

    public PitRetroStore(PayDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID actor() {
        return TenantContext.current().userAccountId();
    }

    // ------------------------------------------------------------------------------------------------ settings

    public void insertSetting(UUID legalEntityId, String mode, LocalDate effectiveFrom, String note) {
        db.jdbc().sql("""
                        insert into pay.pit_retro_setting (tenant_id, id, legal_entity_id, mode, effective_from, note,
                               created_by)
                        values (:t, :id, :le, :m, :f, :n, :u)""")
                .param("t", tenant()).param("id", Ids.newId()).param("le", legalEntityId).param("m", mode)
                .param("f", effectiveFrom.withDayOfMonth(1)).param("n", note).param("u", actor()).update();
    }

    public boolean settingExists(UUID legalEntityId, LocalDate effectiveFrom) {
        return db.jdbc().sql("""
                        select exists (select 1 from pay.pit_retro_setting
                                        where tenant_id = :t and legal_entity_id = :le and effective_from = :f)""")
                .param("t", tenant()).param("le", legalEntityId).param("f", effectiveFrom.withDayOfMonth(1))
                .query(Boolean.class).single();
    }

    public List<Setting> settings(UUID legalEntityId) {
        return db.jdbc().sql("""
                        select id, legal_entity_id, mode, effective_from, note, created_at from pay.pit_retro_setting
                         where tenant_id = :t and legal_entity_id = :le order by effective_from desc""")
                .param("t", tenant()).param("le", legalEntityId).query(PitRetroStore::setting).list();
    }

    /** The setting in force for a payment month. */
    public Optional<Setting> inForce(UUID legalEntityId, LocalDate paymentMonth) {
        return db.jdbc().sql("""
                        select id, legal_entity_id, mode, effective_from, note, created_at from pay.pit_retro_setting
                         where tenant_id = :t and legal_entity_id = :le and effective_from <= :m
                         order by effective_from desc limit 1""")
                .param("t", tenant()).param("le", legalEntityId).param("m", paymentMonth.withDayOfMonth(1))
                .query(PitRetroStore::setting).optional();
    }

    // ------------------------------------------------------------------------------------------------ recalcs

    public void replace(Recalc r) {
        db.jdbc().sql("delete from pay.pit_retro_recalc where tenant_id = :t and run_id = :r and retro_case_id = :c")
                .param("t", tenant()).param("r", r.runId()).param("c", r.retroCaseId()).update();
        db.jdbc().sql("""
                        insert into pay.pit_retro_recalc (tenant_id, id, run_id, retro_case_id, employment_id,
                               person_id, legal_entity_id, origin_month, payment_month, residency,
                               base_taxable_amount, taxable_delta_amount, original_tax_amount,
                               recalculated_tax_amount, tax_delta_amount, created_by)
                        values (:t, :id, :r, :c, :e, :p, :le, :om, :pm, :res, :base, :td, :ot, :rt, :dt, :u)""")
                .param("t", tenant()).param("id", Ids.newId()).param("r", r.runId()).param("c", r.retroCaseId())
                .param("e", r.employmentId()).param("p", r.personId()).param("le", r.legalEntityId())
                .param("om", r.originMonth().withDayOfMonth(1)).param("pm", r.paymentMonth().withDayOfMonth(1))
                .param("res", r.residency()).param("base", r.baseTaxable()).param("td", r.taxableDelta())
                .param("ot", r.originalTax()).param("rt", r.recalculatedTax()).param("dt", r.taxDelta())
                .param("u", actor()).update();
    }

    public void deleteRun(UUID runId) {
        db.jdbc().sql("delete from pay.pit_retro_recalc where tenant_id = :t and run_id = :r")
                .param("t", tenant()).param("r", runId).update();
    }

    public void deleteOfRun(UUID runId, UUID retroCaseId) {
        db.jdbc().sql("delete from pay.pit_retro_recalc where tenant_id = :t and run_id = :r and retro_case_id = :c")
                .param("t", tenant()).param("r", runId).param("c", retroCaseId).update();
    }

    private static final String RECALC = """
            select x.id, x.run_id, r.status as run_status, x.retro_case_id, x.employment_id, x.person_id,
                   x.legal_entity_id, x.origin_month, x.payment_month, x.residency, x.base_taxable_amount,
                   x.taxable_delta_amount, x.original_tax_amount, x.recalculated_tax_amount, x.tax_delta_amount
              from pay.pit_retro_recalc x
              join pay.payroll_run r on r.tenant_id = x.tenant_id and r.id = x.run_id""";

    /** Recalculations of frozen runs (SUBMITTED or later) for an employment and origin month, except a run. */
    public List<Recalc> frozenOf(UUID employmentId, LocalDate originMonth, UUID exceptRunId) {
        return db.jdbc().sql(RECALC + " " + """
                         where x.tenant_id = :t and x.employment_id = :e and x.origin_month = :m
                           and r.status in (:st) and x.run_id <> :ex""")
                .param("t", tenant()).param("e", employmentId).param("m", originMonth.withDayOfMonth(1))
                .param("st", PitStore.FROZEN).param("ex", exceptRunId).query(PitRetroStore::recalc).list();
    }

    /** Recalculations written by a run (every origin month). */
    public List<Recalc> ofRun(UUID runId) {
        return db.jdbc().sql(RECALC + " " + """
                         where x.tenant_id = :t and x.run_id = :r
                         order by x.legal_entity_id, x.origin_month""")
                .param("t", tenant()).param("r", runId).query(PitRetroStore::recalc).list();
    }

    /** Recalculations of a legal entity's origin months (every run status; the caller filters). */
    public List<Recalc> ofLegalEntity(UUID legalEntityId, LocalDate fromMonth, LocalDate toMonth) {
        return db.jdbc().sql(RECALC + " " + """
                         where x.tenant_id = :t and x.legal_entity_id = :le and x.origin_month between :f and :to
                         order by x.origin_month, x.employment_id, x.payment_month""")
                .param("t", tenant()).param("le", legalEntityId).param("f", fromMonth.withDayOfMonth(1))
                .param("to", toMonth.withDayOfMonth(1)).query(PitRetroStore::recalc).list();
    }

    /**
     * Frozen recalculations of a person's tax year across the tenant's employments and legal entities (PAY-P2-20,
     * BR-PAY-063: a transfer within the group), by origin month.
     */
    public List<Recalc> frozenOfPersonYear(UUID personId, int taxYear) {
        return db.jdbc().sql(RECALC + " " + """
                         where x.tenant_id = :t and x.person_id = :p and r.status in (:st)
                           and x.origin_month >= :f and x.origin_month < :to
                         order by x.origin_month, x.employment_id""")
                .param("t", tenant()).param("p", personId).param("st", PitStore.FROZEN)
                .param("f", LocalDate.of(taxYear, 1, 1)).param("to", LocalDate.of(taxYear + 1, 1, 1))
                .query(PitRetroStore::recalc).list();
    }

    private static Setting setting(ResultSet rs, int n) throws SQLException {
        OffsetDateTime c = rs.getObject("created_at", OffsetDateTime.class);
        return new Setting(rs.getObject("id", UUID.class), rs.getObject("legal_entity_id", UUID.class),
                rs.getString("mode"), rs.getObject("effective_from", LocalDate.class), rs.getString("note"),
                c == null ? null : c.toInstant());
    }

    private static Recalc recalc(ResultSet rs, int n) throws SQLException {
        return new Recalc(rs.getObject("id", UUID.class), rs.getObject("run_id", UUID.class),
                rs.getString("run_status"), rs.getObject("retro_case_id", UUID.class),
                rs.getObject("employment_id", UUID.class), rs.getObject("person_id", UUID.class),
                rs.getObject("legal_entity_id", UUID.class), rs.getObject("origin_month", LocalDate.class),
                rs.getObject("payment_month", LocalDate.class), rs.getString("residency"),
                rs.getBigDecimal("base_taxable_amount"), rs.getBigDecimal("taxable_delta_amount"),
                rs.getBigDecimal("original_tax_amount"), rs.getBigDecimal("recalculated_tax_amount"),
                rs.getBigDecimal("tax_delta_amount"));
    }
}
