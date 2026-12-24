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

    /** The origin runs of an employment whose periods overlap {@code [from, to]} (to null = open). */
    public List<Origin> originsOverlapping(UUID employment, LocalDate from, LocalDate to) {
        return db.jdbc().sql(ORIGIN + """
                        select o.* from origin o
                         where o.period_end >= :from and (cast(:to as date) is null or o.period_start <= cast(:to as date))
                         order by o.period_start
                        """)
                .param("t", tenant()).param("le", null).param("emp", employment).param("from", from)
                .param("to", to).query((rs, n) -> origin(rs)).list();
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

    // ============================================================================================ retro pay (US-PAY-086)

    /** A retro item of a paying run. */
    public record NewItem(UUID caseId, UUID employmentId, UUID legalEntityId, LocalDate originMonth,
            UUID originRunId, UUID componentId, String componentCode, java.math.BigDecimal original,
            java.math.BigDecimal recalculated, java.math.BigDecimal delta, java.math.BigDecimal taxableDelta,
            String cause, UUID targetRunId) {
    }

    /** A retro item as reported. */
    public record ItemRow(UUID id, UUID caseId, UUID employmentId, LocalDate originMonth, UUID originRunId,
            String componentCode, java.math.BigDecimal original, java.math.BigDecimal recalculated,
            java.math.BigDecimal delta, java.math.BigDecimal taxableDelta, String cause, UUID targetRunId,
            String status, UUID legalEntityId) {
    }

    /** The run gives back the cases it included (recalculation, cancel, delete): DETECTED again, items removed. */
    public void release(UUID runId) {
        db.jdbc().sql("""
                        delete from pay.retro_item where tenant_id = :t and target_run_id = :r and status = 'INCLUDED'
                        """).param("t", tenant()).param("r", runId).update();
        db.jdbc().sql("""
                        update pay.retro_case set status = 'DETECTED', target_run_id = null, updated_at = now(),
                               version = version + 1
                         where tenant_id = :t and target_run_id = :r and status = 'INCLUDED'
                        """).param("t", tenant()).param("r", runId).update();
    }

    /** The run takes the DETECTED cases of its employments from earlier periods of its legal entity. */
    public int include(UUID runId, UUID le, LocalDate periodMonth, Collection<UUID> employments) {
        if (employments.isEmpty()) {
            return 0;
        }
        return db.jdbc().sql("""
                        update pay.retro_case set status = 'INCLUDED', target_run_id = :r, updated_at = now(),
                               version = version + 1
                         where tenant_id = :t and legal_entity_id = :le and status = 'DETECTED'
                           and origin_period_month < :m and employment_id in (:e)
                        """)
                .param("r", runId).param("t", tenant()).param("le", le).param("m", periodMonth)
                .param("e", employments).update();
    }

    /** What the origin run itself paid the employment, per component (its own lines, not retro lines). */
    public Map<String, vn.yourhrm.payroll.internal.domain.run.RetroDeltas.Amount> originAmounts(UUID runId,
            LocalDate periodMonth, UUID employment) {
        Map<String, vn.yourhrm.payroll.internal.domain.run.RetroDeltas.Amount> out = new LinkedHashMap<>();
        db.jdbc().sql("""
                        select component_code, min(source_ref ->> 'kind') as kind, sum(amount) as amount,
                               sum(coalesce(taxable_amount, 0)) as taxable
                          from pay.result_line
                         where tenant_id = :t and period_month = :pm and run_id = :r and employment_id = :e
                           and retro_of_period is null
                         group by component_code
                        """)
                .param("t", tenant()).param("pm", periodMonth).param("r", runId).param("e", employment)
                .query((rs, n) -> new vn.yourhrm.payroll.internal.domain.run.RetroDeltas.Amount(rs.getString(1),
                        rs.getString(2), rs.getBigDecimal(3), rs.getBigDecimal(4)))
                .list().forEach(a -> out.put(a.code(), a));
        return out;
    }

    /** Retro deltas of the origin run already paid to the employment, per component. */
    public Map<String, vn.yourhrm.payroll.internal.domain.run.RetroDeltas.Amount> paidAmounts(UUID originRunId,
            UUID employment) {
        Map<String, vn.yourhrm.payroll.internal.domain.run.RetroDeltas.Amount> out = new LinkedHashMap<>();
        db.jdbc().sql("""
                        select component_code, sum(delta_amount), sum(coalesce(delta_taxable_amount, 0))
                          from pay.retro_item
                         where tenant_id = :t and origin_run_id = :r and employment_id = :e and status = 'PAID'
                         group by component_code
                        """)
                .param("t", tenant()).param("r", originRunId).param("e", employment)
                .query((rs, n) -> new vn.yourhrm.payroll.internal.domain.run.RetroDeltas.Amount(rs.getString(1),
                        null, rs.getBigDecimal(2), rs.getBigDecimal(3)))
                .list().forEach(a -> out.put(a.code(), a));
        return out;
    }

    public void insertItem(NewItem i) {
        db.jdbc().sql("""
                        insert into pay.retro_item (tenant_id, employment_id, legal_entity_id, origin_period_month,
                               origin_run_id, component_id, component_code, original_amount, recalculated_amount,
                               delta_amount, delta_taxable_amount, cause, cause_ref, retro_case_id, target_run_id,
                               status, created_by, updated_by)
                        values (:t, :e, :le, :m, :o, :c, :code, :orig, :recalc, :delta, :tax, :cause,
                                cast(:ref as jsonb), :case, :target, 'INCLUDED', :u, :u)
                        """)
                .param("t", tenant()).param("e", i.employmentId()).param("le", i.legalEntityId())
                .param("m", i.originMonth()).param("o", i.originRunId()).param("c", i.componentId())
                .param("code", i.componentCode()).param("orig", i.original()).param("recalc", i.recalculated())
                .param("delta", i.delta()).param("tax", i.taxableDelta()).param("cause", i.cause())
                .param("ref", json.writeValueAsString(Map.of("caseId", i.caseId().toString())))
                .param("case", i.caseId()).param("target", i.targetRunId()).param("u", user()).update();
    }

    /** The paying run was approved: its items PAID, its cases PAID (or NO_DELTA when nothing differed). */
    public void paid(UUID runId) {
        db.jdbc().sql("""
                        update pay.retro_item set status = 'PAID', updated_at = now(), version = version + 1
                         where tenant_id = :t and target_run_id = :r and status = 'INCLUDED'
                        """).param("t", tenant()).param("r", runId).update();
        db.jdbc().sql("""
                        update pay.retro_case c
                           set status = case when exists (select 1 from pay.retro_item i where i.tenant_id = c.tenant_id
                                                            and i.retro_case_id = c.id and i.target_run_id = c.target_run_id)
                                             then 'PAID' else 'NO_DELTA' end,
                               resolved_at = now(), updated_at = now(), version = c.version + 1
                         where c.tenant_id = :t and c.target_run_id = :r and c.status = 'INCLUDED'
                        """).param("t", tenant()).param("r", runId).update();
    }

    /** The paying run was unlocked: its items and cases are included again (recalculated before re-approval). */
    public void unpaid(UUID runId) {
        db.jdbc().sql("""
                        update pay.retro_item set status = 'INCLUDED', updated_at = now(), version = version + 1
                         where tenant_id = :t and target_run_id = :r and status = 'PAID'
                        """).param("t", tenant()).param("r", runId).update();
        db.jdbc().sql("""
                        update pay.retro_case set status = 'INCLUDED', resolved_at = null, updated_at = now(),
                               version = version + 1
                         where tenant_id = :t and target_run_id = :r and status in ('PAID','NO_DELTA')
                        """).param("t", tenant()).param("r", runId).update();
    }

    /**
     * Dev2 pay-p2 (PAY-P2-11): the paying run {@code reversedRunId} was reversed by {@code reversalRunId}, so what it
     * paid as retro is no longer paid. Its PAID items become CANCELLED (kept, row-audited; no longer counted by
     * {@link #paidAmounts}) and its PAID cases DETECTED again without a target, with a note and a cause reference to
     * the reversal, so the next paying run of the employment (the re-run of the period or the next regular run) pays
     * the delta again, once. When the origin and employment already have an open case (a later detection), the
     * reversed case is CANCELLED instead and the open case pays the whole delta; a run that already included it is
     * stale. NO_DELTA cases paid nothing and stay.
     *
     * @return the number of cases reopened or merged
     */
    public int reopenPaidBy(UUID reversedRunId, UUID reversalRunId, String reversalRunNo) {
        db.jdbc().sql("""
                        update pay.retro_item set status = 'CANCELLED', updated_at = now(), updated_by = :u,
                               version = version + 1
                         where tenant_id = :t and target_run_id = :r and status = 'PAID'
                        """).param("u", user()).param("t", tenant()).param("r", reversedRunId).update();
        List<Case> paid = list(null, null, "PAID", reversedRunId);
        String note = "Reopened: the paying run was reversed by " + reversalRunNo;
        Map<String, Object> ref = new LinkedHashMap<>();
        ref.put("cause", "REVERSAL");
        ref.put("ref", "reversal:" + reversalRunId);
        ref.put("reversedRunId", reversedRunId.toString());
        ref.put("reversalRunId", reversalRunId.toString());
        ref.put("reversalRunNo", reversalRunNo);
        String refJson = json.writeValueAsString(List.of(ref));
        for (Case c : paid) {
            Optional<Case> open = db.jdbc().sql("""
                            select * from pay.retro_case
                             where tenant_id = :t and origin_run_id = :o and employment_id = :e
                               and status in ('DETECTED','INCLUDED') for update
                            """)
                    .param("t", tenant()).param("o", c.originRunId()).param("e", c.employmentId())
                    .query((rs, n) -> row(rs)).optional();
            if (open.isEmpty()) {
                db.jdbc().sql("""
                                update pay.retro_case
                                   set status = 'DETECTED', target_run_id = null, resolved_at = null, note = :n,
                                       cause_refs = cause_refs || cast(:refs as jsonb), updated_at = now(),
                                       updated_by = :u, version = version + 1
                                 where tenant_id = :t and id = :id
                                """)
                        .param("n", note).param("refs", refJson).param("u", user()).param("t", tenant())
                        .param("id", c.id()).update();
                continue;
            }
            db.jdbc().sql("""
                            update pay.retro_case set status = 'CANCELLED', note = :n, resolved_at = now(),
                                   cause_refs = cause_refs || cast(:refs as jsonb), updated_at = now(),
                                   updated_by = :u, version = version + 1
                             where tenant_id = :t and id = :id
                            """)
                    .param("n", note + "; paid again by the open case " + open.get().id()).param("refs", refJson)
                    .param("u", user()).param("t", tenant()).param("id", c.id()).update();
            if (open.get().targetRunId() == null) {
                continue;
            }
            db.jdbc().sql("""
                            update pay.payroll_run r
                               set is_stale = true, stale_reason = 'RETRO_DETECTED', updated_at = now(),
                                   version = r.version + 1
                             where r.tenant_id = :t and r.id = :run
                               and r.status in ('DRAFT','CALCULATED','REJECTED') and not r.is_stale
                            """)
                    .param("t", tenant()).param("run", open.get().targetRunId()).update();
        }
        return paid.size();
    }

    /** The retro report: items by paying run and / or legal entity and origin months. */
    public List<ItemRow> items(UUID targetRunId, UUID le, LocalDate fromMonth, LocalDate toMonth) {
        return db.jdbc().sql("""
                        select id, retro_case_id, employment_id, origin_period_month, origin_run_id, component_code,
                               original_amount, recalculated_amount, delta_amount, delta_taxable_amount, cause,
                               target_run_id, status, legal_entity_id
                          from pay.retro_item
                         where tenant_id = :t and (cast(:r as uuid) is null or target_run_id = cast(:r as uuid))
                           and (cast(:le as uuid) is null or legal_entity_id = cast(:le as uuid))
                           and (cast(:f as date) is null or origin_period_month >= cast(:f as date))
                           and (cast(:to as date) is null or origin_period_month <= cast(:to as date))
                           and status <> 'CANCELLED'
                         order by origin_period_month, employment_id, component_code
                        """)
                .param("t", tenant()).param("r", targetRunId).param("le", le).param("f", fromMonth)
                .param("to", toMonth)
                .query((rs, n) -> new ItemRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getObject(4, LocalDate.class), rs.getObject(5, UUID.class),
                        rs.getString(6), rs.getBigDecimal(7), rs.getBigDecimal(8), rs.getBigDecimal(9),
                        rs.getBigDecimal(10), rs.getString(11), rs.getObject(12, UUID.class), rs.getString(13),
                        rs.getObject(14, UUID.class)))
                .list();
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
