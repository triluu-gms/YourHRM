package vn.yourhrm.payroll.internal.infra.jobs;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.PlatformContext;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * SQL of the payroll nightly job (BR-PAY-084, BR-PAY-123; P21-01/P21-02): the tenants to run for
 * ({@code pay.job_tenants()}, platform purpose), the close-hold mirror rows to reconcile, the anchors of the records
 * under a retention class and {@code pay.job_report}. Every tenant read runs in its own read transaction on Payroll's
 * pool with the caller's tenant bound.
 */
@Component
public class PayJobStore {

    /** One current close-hold mirror row with its run. */
    public record MirrorRow(UUID runId, String runNo, String runStatus, boolean runStale, LocalDate periodMonth,
            UUID attPeriodId, UUID attResultId, int resultVersion, String scope, UUID employmentId, String holdStatus,
            UUID attHoldId) {
    }

    /** A run as the orphan check needs it. */
    public record RunState(UUID id, String runNo, String status) {
    }

    /** Records of one retention class of one legal entity whose anchor is before the cut-off. */
    public record Expired(int count, LocalDate oldestAnchor) {
    }

    /** A stored report. */
    public record Report(UUID id, String jobCode, LocalDate runOn, String triggerType, String outcome,
            int incidentCount, List<Map<String, Object>> steps, Instant startedAt, Instant finishedAt,
            UUID createdBy) {
    }

    /**
     * The anchor date of each record of a retention class (US-PAY-113 categories), for the current tenant and
     * {@code :le}. SI_RECORD is anchored on the employment end: payroll takes the last contribution month of the
     * employment as its proxy (no contribution is due after the end), plus the declaration month.
     */
    private static final Map<String, String> ANCHORS = Map.of(
            "PAYROLL_RESULT", """
                    select (period_month + interval '1 month' - interval '1 day')::date as anchor from pay.payroll_run
                     where tenant_id = :t and legal_entity_id = :le and status in ('APPROVED','PAID','CLOSED')""",
            "PAYROLL_RETURN", """
                    select period_start_month::date as anchor from pay.pit_declaration
                     where tenant_id = :t and legal_entity_id = :le
                    union all
                    select make_date(tax_year, 12, 31) from pay.pit_finalisation
                     where tenant_id = :t and legal_entity_id = :le
                    union all
                    select issue_date from pay.pit_certificate where tenant_id = :t and legal_entity_id = :le""",
            "SI_RECORD", """
                    select max(contribution_month)::date as anchor from pay.si_contribution
                     where tenant_id = :t and legal_entity_id = :le group by employment_id
                    union all
                    select declaration_month::date from pay.si_declaration
                     where tenant_id = :t and legal_entity_id = :le""",
            "BANK_PAYMENT_FILE", """
                    select payment_date as anchor from pay.bank_payment_file
                     where tenant_id = :t and legal_entity_id = :le""",
            "GL_JOURNAL", """
                    select posting_date as anchor from pay.gl_journal where tenant_id = :t and legal_entity_id = :le""");

    private static final TypeReference<List<Map<String, Object>>> STEPS = new TypeReference<>() {
    };

    private final PayDb db;
    private final JsonMapper json;
    private final TransactionTemplate tx;
    private final TransactionTemplate readTx;

    public PayJobStore(PayDb db, JsonMapper json, @Qualifier(PayDb.TX) PlatformTransactionManager payTm) {
        this.db = db;
        this.json = json;
        this.tx = new TransactionTemplate(payTm);
        this.readTx = new TransactionTemplate(payTm);
        this.readTx.setReadOnly(true);
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    /** Tenant ids with payroll data (no tenant bound; platform purpose). */
    public List<UUID> tenants() {
        try {
            return PlatformContext.call("pay-job-tenants", () -> readTx.execute(s -> db.jdbc()
                    .sql("select * from pay.job_tenants()").query(UUID.class).list()));
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Current mirror rows of the runs of a period from {@code fromMonth} on, and of every SUBMITTED run whatever its
     * period (the hold must be live).
     */
    public List<MirrorRow> mirrorRows(LocalDate fromMonth) {
        return read(() -> db.jdbc().sql("""
                        select r.id, r.run_no, r.status, r.is_stale, r.period_month, v.att_period_id, v.att_result_id,
                               v.result_version, v.result_scope, v.employment_id, v.hold_status, v.att_hold_id
                          from pay.payroll_run r
                          join pay.run_attendance_version v
                            on v.tenant_id = r.tenant_id and v.payroll_run_id = r.id and v.superseded_at is null
                         where r.tenant_id = :t and (r.period_month >= :m or r.status = 'SUBMITTED')
                         order by r.period_month, r.run_no, v.created_at, v.id""")
                .param("t", tenant()).param("m", fromMonth)
                .query((rs, n) -> new MirrorRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getBoolean(4), rs.getObject(5, LocalDate.class), rs.getObject(6, UUID.class),
                        rs.getObject(7, UUID.class), rs.getInt(8), rs.getString(9), rs.getObject(10, UUID.class),
                        rs.getString(11), rs.getObject(12, UUID.class))).list());
    }

    /** The runs among {@code ids} that exist in the current tenant. */
    public List<RunState> runs(Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        return read(() -> db.jdbc().sql("""
                        select id, run_no, status from pay.payroll_run where tenant_id = :t and id in (:ids)""")
                .param("t", tenant()).param("ids", ids)
                .query((rs, n) -> new RunState(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3)))
                .list());
    }

    /** Legal entities of the current tenant that hold records of any retention class. */
    public List<UUID> retentionLegalEntities() {
        return read(() -> db.jdbc().sql("""
                        select legal_entity_id from pay.payroll_run where tenant_id = :t
                        union select legal_entity_id from pay.pit_declaration where tenant_id = :t
                        union select legal_entity_id from pay.pit_finalisation where tenant_id = :t
                        union select legal_entity_id from pay.pit_certificate where tenant_id = :t
                        union select legal_entity_id from pay.si_contribution where tenant_id = :t
                        union select legal_entity_id from pay.si_declaration where tenant_id = :t
                        union select legal_entity_id from pay.bank_payment_file where tenant_id = :t
                        union select legal_entity_id from pay.gl_journal where tenant_id = :t""")
                .param("t", tenant()).query(UUID.class).list());
    }

    /** Records of the class and legal entity anchored before {@code cutoff} (kept until anchor + years). */
    public Expired expired(String category, UUID legalEntityId, LocalDate cutoff) {
        String anchors = ANCHORS.get(category);
        if (anchors == null) {
            throw new IllegalArgumentException("Unknown retention class " + category);
        }
        return read(() -> db.jdbc().sql("select count(*)::int, min(anchor) from (" + anchors
                        + ") a where anchor < :cut")
                .param("t", tenant()).param("le", legalEntityId).param("cut", cutoff)
                .query((rs, n) -> new Expired(rs.getInt(1), rs.getObject(2, LocalDate.class))).single());
    }

    public UUID insertReport(String jobCode, LocalDate runOn, String triggerType, String outcome, int incidents,
            String stepsJson, Instant startedAt, UUID createdBy) {
        UUID id = Ids.newId();
        tx.executeWithoutResult(s -> db.jdbc().sql("""
                        insert into pay.job_report (tenant_id, id, job_code, run_on, trigger_type, outcome,
                               incident_count, steps, started_at, created_by)
                        values (:t, :id, :code, :on, :trig, :outcome, :n, cast(:steps as jsonb), :start, :by)""")
                .param("t", tenant()).param("id", id).param("code", jobCode).param("on", runOn)
                .param("trig", triggerType).param("outcome", outcome).param("n", incidents)
                .param("steps", stepsJson).param("start", OffsetDateTime.ofInstant(startedAt, java.time.ZoneOffset.UTC))
                .param("by", createdBy).update());
        return id;
    }

    private static final String REPORT = """
            select id, job_code, run_on, trigger_type, outcome, incident_count, steps::text, started_at, finished_at,
                   created_by from pay.job_report
            """;

    /** The latest reports of the tenant, newest first. */
    public List<Report> reports(String jobCode, int limit) {
        return read(() -> db.jdbc().sql(REPORT + """
                         where tenant_id = :t and job_code = :code
                         order by run_on desc, finished_at desc, id desc limit :n""")
                .param("t", tenant()).param("code", jobCode).param("n", limit).query((rs, n) -> report(rs, n)).list());
    }

    public Optional<Report> report(UUID id) {
        return read(() -> db.jdbc().sql(REPORT + " where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", id).query((rs, n) -> report(rs, n)).optional());
    }

    private Report report(ResultSet rs, int n) throws SQLException {
        return new Report(rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, LocalDate.class),
                rs.getString(4), rs.getString(5), rs.getInt(6), json.readValue(rs.getString(7), STEPS),
                rs.getObject(8, OffsetDateTime.class).toInstant(), rs.getObject(9, OffsetDateTime.class).toInstant(),
                rs.getObject(10, UUID.class));
    }

    private <T> T read(Supplier<T> work) {
        return readTx.execute(s -> work.get());
    }
}
