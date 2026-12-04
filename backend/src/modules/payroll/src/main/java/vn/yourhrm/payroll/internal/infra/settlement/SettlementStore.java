package vn.yourhrm.payroll.internal.infra.settlement;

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

/** Final settlements of leavers ({@code pay.final_settlement}, US-PAY-087/088). */
@Component
public class SettlementStore {

    public record Row(UUID id, UUID employmentId, UUID personId, UUID legalEntityId, UUID terminationRefId,
            LocalDate terminationDate, LocalDate lastWorkingDate, String reasonCode, String separationType,
            String initiatedBy, Integer noticeShortfallDays, LocalDate deadlineDate, String status, UUID runId,
            BigDecimal serviceMonths, BigDecimal paidServiceMonths, BigDecimal uiMonthsExcluded,
            BigDecimal severanceBasisAmount, BigDecimal severanceAmount, String severanceKind, String itemsJson,
            UUID statementDocumentId, String statementLanguage, LocalDate paidAt, int version,
            BigDecimal severanceYears, String servicePeriodsJson) {
    }

    public record NewSettlement(UUID employmentId, UUID personId, UUID legalEntityId, UUID terminationRefId,
            LocalDate terminationDate, LocalDate lastWorkingDate, String reasonCode, String separationType,
            String initiatedBy, Integer noticeShortfallDays, LocalDate deadlineDate) {
    }

    private final PayDb db;

    public SettlementStore(PayDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID user() {
        return TenantContext.current().userAccountId();
    }

    public UUID insert(NewSettlement s) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into pay.final_settlement (tenant_id, id, employment_id, person_id, legal_entity_id,
                               termination_ref_id, termination_date, last_working_date, reason_code, separation_type,
                               initiated_by, notice_shortfall_days, deadline_date, created_by, updated_by)
                        values (:t, :id, :e, :p, :le, :ref, :td, :lwd, :reason, :st, :ib, :ns, :dl, :u, :u)
                        """)
                .param("t", tenant()).param("id", id).param("e", s.employmentId()).param("p", s.personId())
                .param("le", s.legalEntityId()).param("ref", s.terminationRefId()).param("td", s.terminationDate())
                .param("lwd", s.lastWorkingDate()).param("reason", s.reasonCode()).param("st", s.separationType())
                .param("ib", s.initiatedBy()).param("ns", s.noticeShortfallDays()).param("dl", s.deadlineDate())
                .param("u", user()).update();
        return id;
    }

    /** People's data of a later event on an open settlement (dates, notice, reason). */
    public void refresh(UUID id, NewSettlement s) {
        db.jdbc().sql("""
                        update pay.final_settlement
                           set termination_ref_id = coalesce(:ref, termination_ref_id), termination_date = :td,
                               last_working_date = coalesce(:lwd, last_working_date), reason_code = :reason,
                               separation_type = coalesce(:st, separation_type),
                               initiated_by = coalesce(:ib, initiated_by),
                               notice_shortfall_days = coalesce(:ns, notice_shortfall_days), deadline_date = :dl,
                               updated_at = now(), updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :id
                        """)
                .param("ref", s.terminationRefId()).param("td", s.terminationDate())
                .param("lwd", s.lastWorkingDate()).param("reason", s.reasonCode()).param("st", s.separationType())
                .param("ib", s.initiatedBy()).param("ns", s.noticeShortfallDays()).param("dl", s.deadlineDate())
                .param("u", user()).param("t", tenant()).param("id", id).update();
    }

    public Optional<Row> get(UUID id, boolean lock) {
        return db.jdbc().sql("select * from pay.final_settlement where tenant_id = :t and id = :id"
                        + (lock ? " for update" : ""))
                .param("t", tenant()).param("id", id).query((rs, n) -> row(rs)).optional();
    }

    /** The settlement of the employment that is not cancelled. */
    public Optional<Row> current(UUID employmentId) {
        return db.jdbc().sql("""
                        select * from pay.final_settlement
                         where tenant_id = :t and employment_id = :e and status <> 'CANCELLED'""")
                .param("t", tenant()).param("e", employmentId).query((rs, n) -> row(rs)).optional();
    }

    public List<Row> list(UUID le, String status) {
        return db.jdbc().sql("""
                        select * from pay.final_settlement
                         where tenant_id = :t and (cast(:le as uuid) is null or legal_entity_id = cast(:le as uuid))
                           and (cast(:s as text) is null or status = cast(:s as text))
                         order by deadline_date, termination_date""")
                .param("t", tenant()).param("le", le).param("s", status).query((rs, n) -> row(rs)).list();
    }

    public void items(UUID id, String itemsJson) {
        db.jdbc().sql("""
                        update pay.final_settlement set items = cast(:i as jsonb), updated_at = now(), updated_by = :u,
                               version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("i", itemsJson).param("u", user()).param("t", tenant()).param("id", id).update();
    }

    /** The status (and the run that calculated it; {@code runId} null keeps it, {@code clearRun} removes it). */
    public void status(UUID id, String status, UUID runId, boolean clearRun) {
        db.jdbc().sql("""
                        update pay.final_settlement
                           set status = :s, run_id = case when :clear then null else coalesce(:r, run_id) end,
                               paid_at = case when :s = 'PAID' then current_date when :s in ('OPEN','CANCELLED')
                                              then null else paid_at end,
                               updated_at = now(), updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("s", status).param("clear", clearRun).param("r", runId).param("u", user())
                .param("t", tenant()).param("id", id).update();
    }

    public void statement(UUID id, UUID documentId, String language) {
        db.jdbc().sql("""
                        update pay.final_settlement set statement_document_id = :d, statement_language = :l,
                               updated_at = now(), updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("d", documentId).param("l", language).param("u", user()).param("t", tenant())
                .param("id", id).update();
    }

    /** The severance computation (US-PAY-088). */
    public void severance(UUID id, BigDecimal serviceMonths, BigDecimal paidServiceMonths, BigDecimal uiMonths,
            BigDecimal basis, BigDecimal amount, String kind, BigDecimal years) {
        db.jdbc().sql("""
                        update pay.final_settlement
                           set service_months = :sm, paid_service_months = :pm, ui_months_excluded = :ui,
                               severance_basis_amount = :b, severance_amount = :a, severance_kind = :k,
                               severance_years = :y,
                               updated_at = now(), updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("sm", serviceMonths).param("pm", paidServiceMonths).param("ui", uiMonths).param("b", basis)
                .param("a", amount).param("k", kind).param("y", years).param("u", user()).param("t", tenant()).param("id", id)
                .update();
    }

    /** People's service periods and the severance kind (US-PAY-088). */
    public void servicePeriods(UUID id, String periodsJson, String kind) {
        db.jdbc().sql("""
                        update pay.final_settlement set service_periods = cast(:p as jsonb), severance_kind = :k,
                               updated_at = now(), updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("p", periodsJson).param("k", kind).param("u", user()).param("t", tenant()).param("id", id)
                .update();
    }

    /** The settlement run is stale (its severance changed). */
    public void runStale(UUID runId, String reason) {
        db.jdbc().sql("""
                        update pay.payroll_run set is_stale = true, stale_reason = :r, updated_at = now(),
                               version = version + 1
                         where tenant_id = :t and id = :id and status in ('DRAFT','CALCULATED','REJECTED')
                           and not is_stale""")
                .param("r", reason).param("t", tenant()).param("id", runId).update();
    }

    private static Row row(ResultSet rs) throws SQLException {
        return new Row(rs.getObject("id", UUID.class), rs.getObject("employment_id", UUID.class),
                rs.getObject("person_id", UUID.class), rs.getObject("legal_entity_id", UUID.class),
                rs.getObject("termination_ref_id", UUID.class), rs.getObject("termination_date", LocalDate.class),
                rs.getObject("last_working_date", LocalDate.class), rs.getString("reason_code"),
                rs.getString("separation_type"), rs.getString("initiated_by"),
                (Integer) rs.getObject("notice_shortfall_days"), rs.getObject("deadline_date", LocalDate.class),
                rs.getString("status"), rs.getObject("run_id", UUID.class), rs.getBigDecimal("service_months"),
                rs.getBigDecimal("paid_service_months"), rs.getBigDecimal("ui_months_excluded"),
                rs.getBigDecimal("severance_basis_amount"), rs.getBigDecimal("severance_amount"),
                rs.getString("severance_kind"), rs.getString("items"), rs.getObject("statement_document_id",
                        UUID.class), rs.getString("statement_language"), rs.getObject("paid_at", LocalDate.class),
                rs.getInt("version"), rs.getBigDecimal("severance_years"), rs.getString("service_periods"));
    }
}
