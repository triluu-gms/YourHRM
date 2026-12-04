package vn.yourhrm.payroll.internal.infra.retro;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Retro work items ({@code pay.retro_case}, US-PAY-085, decision P14-02) and the scans that find them: a change
 * People recorded after the watermark of an approved REGULAR / FINAL_SETTLEMENT run that touches its period.
 */
@Component
public class RetroStore {

    /** Origin runs: the latest approved REGULAR / FINAL_SETTLEMENT run per employment and pay period. */
    private static final String ORIGIN = """
            with origin as (
              select distinct on (re.employment_id, r.pay_period_id)
                     r.id as run_id, r.pay_period_id, r.period_month, r.people_watermark, r.tax_month,
                     r.legal_entity_id, re.employment_id, re.person_id, p.period_start, p.period_end
                from pay.payroll_run r
                join pay.run_employee re on re.tenant_id = r.tenant_id and re.run_id = r.id
                join pay.pay_period p on p.tenant_id = r.tenant_id and p.id = r.pay_period_id
               where r.tenant_id = :t and r.status in ('APPROVED','PAID','CLOSED')
                 and r.run_type in ('REGULAR','FINAL_SETTLEMENT')
                 and (cast(:le as uuid) is null or r.legal_entity_id = cast(:le as uuid))
                 and (cast(:emp as uuid) is null or re.employment_id = cast(:emp as uuid))
               order by re.employment_id, r.pay_period_id, r.approved_at desc nulls last, r.id desc
            )
            """;

    /** An approved run of a period the change touches. */
    public record Origin(UUID runId, UUID payPeriodId, LocalDate periodMonth, LocalDate periodStart,
            LocalDate periodEnd, LocalDate taxMonth, UUID legalEntityId, UUID employmentId, UUID personId) {
    }

    /** A detection: the origin, the cause and what was seen ({@code ref} identifies it for dedupe). */
    public record Detection(Origin origin, String cause, String ref, Map<String, Object> detail) {
    }

    public record Case(UUID id, UUID employmentId, UUID personId, UUID legalEntityId, UUID originRunId,
            UUID originPayPeriodId, LocalDate originPeriodMonth, List<String> causes, String causeRefsJson,
            String status, UUID targetRunId, Instant detectedAt, Instant resolvedAt, String note, int version) {
    }

    private final PayDb db;
    private final JsonMapper json;

    public RetroStore(PayDb db, JsonMapper json) {
        this.db = db;
        this.json = json;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID user() {
        return TenantContext.current().userAccountId();
    }

    // ============================================================================================ scans

    /** Salary / allowance versions recorded after the origin run's watermark that overlap its period. */
    public List<Detection> salaryChanges(UUID le, UUID employment) {
        return db.jdbc().sql(ORIGIN + """
                        select o.*, s.salary_record_id::text as ref, s.recorded_at as at, s.valid_from
                          from origin o
                          join pay.ext_hr_salary s on s.tenant_id = :t and s.employment_id = o.employment_id
                         where s.recorded_at > o.people_watermark
                           and s.valid_during && daterange(o.period_start, o.period_end, '[]')
                         order by o.period_start, o.employment_id
                        """)
                .param("t", tenant()).param("le", le).param("emp", employment)
                .query((rs, n) -> detection(rs, "SALARY", "salary:" + rs.getString("ref"), Map.of(
                        "salaryRecordId", rs.getString("ref"), "validFrom", rs.getObject("valid_from",
                                LocalDate.class).toString(), "recordedAt", instant(rs, "at").toString())))
                .list();
    }

    /** Dependant registrations synchronised after the watermark that start in or before the origin tax month. */
    public List<Detection> dependantChanges(UUID le, UUID employment) {
        return db.jdbc().sql(ORIGIN + """
                        select o.*, c.dependant_id::text as ref, c.synced_at as at
                          from origin o
                          join pay.ext_hr_dependant_claim c on c.tenant_id = :t and c.employment_id = o.employment_id
                         where o.people_watermark is not null and c.synced_at > o.people_watermark
                           and c.from_month <= o.tax_month
                         order by o.period_start, o.employment_id
                        """)
                .param("t", tenant()).param("le", le).param("emp", employment)
                .query((rs, n) -> detection(rs, "DEPENDANT", "dependant:" + rs.getString("ref") + "@"
                        + instant(rs, "at"), Map.of("dependantId", rs.getString("ref"))))
                .list();
    }

    /** The origin runs of an employment whose tax month is in {@code [from, to)} (to null = open). */
    public List<Origin> originsByTaxMonth(UUID employment, LocalDate from, LocalDate to) {
        return db.jdbc().sql(ORIGIN + """
                        select o.* from origin o
                         where o.tax_month >= :from and (cast(:to as date) is null or o.tax_month < cast(:to as date))
                         order by o.period_start
                        """)
                .param("t", tenant()).param("le", null).param("emp", employment)
                .param("from", from.withDayOfMonth(1)).param("to", to)
                .query((rs, n) -> origin(rs)).list();
    }

    /** The origin run of an employment whose period contains {@code day}. */
    public Optional<Origin> originAt(UUID employment, LocalDate day) {
        return db.jdbc().sql(ORIGIN + "select o.* from origin o where :d between o.period_start and o.period_end")
                .param("t", tenant()).param("le", null).param("emp", employment).param("d", day)
                .query((rs, n) -> origin(rs)).optional();
    }

    /** The employments of approved REGULAR / FINAL_SETTLEMENT runs that are still the origin of their period. */
    public List<Origin> originsOfRuns(Collection<UUID> runIds) {
        if (runIds.isEmpty()) {
            return List.of();
        }
        return db.jdbc().sql(ORIGIN + "select o.* from origin o where o.run_id in (:ids) order by o.period_start")
                .param("t", tenant()).param("le", null).param("emp", null).param("ids", runIds)
                .query((rs, n) -> origin(rs)).list();
    }

    private Detection detection(ResultSet rs, String cause, String ref, Map<String, Object> detail)
            throws SQLException {
        return new Detection(origin(rs), cause, ref, detail);
    }

    private static Origin origin(ResultSet rs) throws SQLException {
        return new Origin(rs.getObject("run_id", UUID.class), rs.getObject("pay_period_id", UUID.class),
                rs.getObject("period_month", LocalDate.class), rs.getObject("period_start", LocalDate.class),
                rs.getObject("period_end", LocalDate.class), rs.getObject("tax_month", LocalDate.class),
                rs.getObject("legal_entity_id", UUID.class), rs.getObject("employment_id", UUID.class),
                rs.getObject("person_id", UUID.class));
    }

    // ============================================================================================ cases

    /**
     * Records a detection: a new DETECTED case of the origin run and employment, or the cause added to the open one.
     * A change already recorded on any case of the origin (same {@code ref}) is ignored.
     *
     * @return the case id when something changed
     */
    public Optional<UUID> record(Detection d) {
        Origin o = d.origin();
        Map<String, Object> ref = new LinkedHashMap<>();
        ref.put("cause", d.cause());
        ref.put("ref", d.ref());
        if (d.detail() != null) {
            ref.putAll(d.detail());
        }
        String refJson = json.writeValueAsString(List.of(ref));
        String probe = json.writeValueAsString(List.of(Map.of("ref", d.ref())));
        boolean seen = db.jdbc().sql("""
                        select exists (select 1 from pay.retro_case
                                        where tenant_id = :t and origin_run_id = :r and employment_id = :e
                                          and cause_refs @> cast(:p as jsonb))
                        """)
                .param("t", tenant()).param("r", o.runId()).param("e", o.employmentId()).param("p", probe)
                .query(Boolean.class).single();
        if (seen) {
            return Optional.empty();
        }
        UUID id = db.jdbc().sql("""
                        insert into pay.retro_case (tenant_id, employment_id, person_id, legal_entity_id, origin_run_id,
                               origin_pay_period_id, origin_period_month, causes, cause_refs, created_by, updated_by)
                        values (:t, :e, :p, :le, :r, :pp, :m, array[cast(:c as text)], cast(:refs as jsonb), :u, :u)
                        on conflict (tenant_id, origin_run_id, employment_id) where status in ('DETECTED','INCLUDED')
                        do update set causes = (select array_agg(distinct x order by x)
                                                  from unnest(pay.retro_case.causes || excluded.causes) x),
                                      cause_refs = pay.retro_case.cause_refs || excluded.cause_refs,
                                      updated_at = now(), updated_by = excluded.updated_by,
                                      version = pay.retro_case.version + 1
                        returning id
                        """)
                .param("t", tenant()).param("e", o.employmentId()).param("p", o.personId())
                .param("le", o.legalEntityId()).param("r", o.runId()).param("pp", o.payPeriodId())
                .param("m", o.periodMonth()).param("c", d.cause()).param("refs", refJson).param("u", user())
                .query(UUID.class).single();
        // a run that already included the case is stale until recalculated
        db.jdbc().sql("""
                        update pay.payroll_run r
                           set is_stale = true, stale_reason = 'RETRO_DETECTED', updated_at = now(),
                               version = r.version + 1
                          from pay.retro_case c
                         where c.tenant_id = :t and c.id = :id and c.status = 'INCLUDED'
                           and r.tenant_id = c.tenant_id and r.id = c.target_run_id
                           and r.status in ('DRAFT','CALCULATED','REJECTED') and not r.is_stale
                        """)
                .param("t", tenant()).param("id", id).update();
        return Optional.of(id);
    }

    public List<Case> list(UUID le, UUID employment, String status, UUID targetRun) {
        return db.jdbc().sql("""
                        select * from pay.retro_case
                         where tenant_id = :t and (cast(:le as uuid) is null or legal_entity_id = cast(:le as uuid))
                           and (cast(:e as uuid) is null or employment_id = cast(:e as uuid))
                           and (cast(:s as text) is null or status = cast(:s as text))
                           and (cast(:r as uuid) is null or target_run_id = cast(:r as uuid))
                         order by origin_period_month, employment_id, detected_at
                        """)
                .param("t", tenant()).param("le", le).param("e", employment).param("s", status).param("r", targetRun)
                .query((rs, n) -> row(rs)).list();
    }

    public Optional<Case> get(UUID id, boolean forUpdate) {
        return db.jdbc().sql("select * from pay.retro_case where tenant_id = :t and id = :id"
                        + (forUpdate ? " for update" : ""))
                .param("t", tenant()).param("id", id).query((rs, n) -> row(rs)).optional();
    }

    /** Cancels a case (with a note); its retro items go with it. */
    public void cancel(UUID id, String note) {
        db.jdbc().sql("""
                        update pay.retro_case set status = 'CANCELLED', target_run_id = null, note = :n,
                               resolved_at = now(), updated_at = now(), updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :id
                        """)
                .param("n", note).param("u", user()).param("t", tenant()).param("id", id).update();
        db.jdbc().sql("delete from pay.retro_item where tenant_id = :t and retro_case_id = :id and status <> 'PAID'")
                .param("t", tenant()).param("id", id).update();
    }

    /** Open cases of an origin run are void once the run is unlocked (it is recalculated as known then). */
    public int cancelForOrigin(UUID originRunId, String note) {
        List<UUID> ids = db.jdbc().sql("""
                        select id from pay.retro_case
                         where tenant_id = :t and origin_run_id = :r and status in ('DETECTED','INCLUDED')
                        """)
                .param("t", tenant()).param("r", originRunId).query(UUID.class).list();
        ids.forEach(i -> cancel(i, note));
        return ids.size();
    }

    private Case row(ResultSet rs) throws SQLException {
        List<String> causes = new ArrayList<>();
        for (Object v : (Object[]) rs.getArray("causes").getArray()) {
            causes.add(String.valueOf(v));
        }
        return new Case(rs.getObject("id", UUID.class), rs.getObject("employment_id", UUID.class),
                rs.getObject("person_id", UUID.class), rs.getObject("legal_entity_id", UUID.class),
                rs.getObject("origin_run_id", UUID.class), rs.getObject("origin_pay_period_id", UUID.class),
                rs.getObject("origin_period_month", LocalDate.class), causes, rs.getString("cause_refs"),
                rs.getString("status"), rs.getObject("target_run_id", UUID.class), instant(rs, "detected_at"),
                instant(rs, "resolved_at"), rs.getString("note"), rs.getInt("version"));
    }

    static Instant instant(ResultSet rs, String col) throws SQLException {
        OffsetDateTime t = rs.getObject(col, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }
}
