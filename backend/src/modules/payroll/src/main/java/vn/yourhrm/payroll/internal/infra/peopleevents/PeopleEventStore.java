package vn.yourhrm.payroll.internal.infra.peopleevents;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * SQL of {@code pay.people_event_intake} (BR-PAY-086 P2, BR-PAY-094; Dev4 pay-p2) and of the Payroll rows the intake
 * creates: variable inputs carrying their People source ({@code variable_input.source_type / source_ref_id}) and the
 * period checks. Runs in the caller's Payroll transaction.
 */
@Component
public class PeopleEventStore {

    /** One intake row. */
    public record Intake(UUID id, String eventType, String sourceKey, UUID sourceRefId, UUID employmentId,
            UUID personId, UUID legalEntityId, LocalDate effectiveDate, LocalDate targetMonth, BigDecimal amount,
            String currencyCode, String componentCode, String referenceNo, String action, String status,
            UUID payPeriodId, String appliedKind, UUID appliedRefId, String message, Map<String, Object> details,
            int attempts, String employeeNo, String fullName, Instant createdAt, Instant updatedAt, int version) {
    }

    public record NewIntake(String eventType, String sourceKey, UUID sourceRefId, UUID employmentId, UUID personId,
            UUID legalEntityId, LocalDate effectiveDate, LocalDate targetMonth, BigDecimal amount,
            String currencyCode, String componentCode, String referenceNo, String action, UUID inboxEventId,
            Map<String, Object> details) {
    }

    /** An open pay period of the employment's pay group. */
    public record Period(UUID id, UUID payGroupId, LocalDate periodMonth, LocalDate periodStart, LocalDate periodEnd,
            String status) {
    }

    private final PayDb db;
    private final JsonMapper json;

    public PeopleEventStore(PayDb db, JsonMapper json) {
        this.db = db;
        this.json = json;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID actor() {
        return TenantContext.current().userAccountId();
    }

    // ============================================================================================ intake

    private static final String SELECT = """
            select i.id, i.event_type, i.source_key, i.source_ref_id, i.employment_id, i.person_id, i.legal_entity_id,
                   i.effective_date, i.target_month, i.amount, i.currency_code, i.component_code, i.reference_no,
                   i.action, i.status, i.pay_period_id, i.applied_kind, i.applied_ref_id, i.message,
                   i.details::text as details, i.attempts, p.employee_no, p.full_name, i.created_at, i.updated_at,
                   i.version
              from pay.people_event_intake i
              left join pay.employee_pay_profile p on p.tenant_id = i.tenant_id and p.employment_id = i.employment_id
            """;

    /** Inserts the intake row; empty when the same source was already received (business dedupe). */
    public Optional<UUID> insert(NewIntake n) {
        UUID id = Ids.newId();
        int rows = db.jdbc().sql("""
                        insert into pay.people_event_intake (tenant_id, id, event_type, source_key, source_ref_id,
                               employment_id, person_id, legal_entity_id, effective_date, target_month, amount,
                               currency_code, component_code, reference_no, action, inbox_event_id, details,
                               created_by, updated_by)
                        values (:t, :id, :type, :key, :ref, :emp, :person, :le, :eff, :month, :amount, :ccy, :code,
                                :no, :action, :inbox, cast(:details as jsonb), :by, :by)
                        on conflict (tenant_id, event_type, source_key) do nothing""")
                .param("t", tenant()).param("id", id).param("type", n.eventType()).param("key", n.sourceKey())
                .param("ref", n.sourceRefId()).param("emp", n.employmentId()).param("person", n.personId())
                .param("le", n.legalEntityId()).param("eff", n.effectiveDate()).param("month", n.targetMonth())
                .param("amount", n.amount()).param("ccy", n.currencyCode()).param("code", n.componentCode())
                .param("no", n.referenceNo()).param("action", n.action()).param("inbox", n.inboxEventId())
                .param("details", json.writeValueAsString(n.details() == null ? Map.of() : n.details()))
                .param("by", actor()).update();
        return rows == 1 ? Optional.of(id) : Optional.empty();
    }

    public Optional<Intake> find(UUID id, boolean forUpdate) {
        return db.jdbc().sql(SELECT + " where i.tenant_id = :t and i.id = :id" + (forUpdate ? " for update of i" : ""))
                .param("t", tenant()).param("id", id).query(this::row).optional();
    }

    public Optional<Intake> bySource(String eventType, String sourceKey) {
        return db.jdbc().sql(SELECT + " where i.tenant_id = :t and i.event_type = :type and i.source_key = :key")
                .param("t", tenant()).param("type", eventType).param("key", sourceKey).query(this::row).optional();
    }

    public List<Intake> list(UUID legalEntityId, UUID employmentId, String status, String eventType, int limit) {
        StringBuilder sql = new StringBuilder(SELECT).append(" where i.tenant_id = :t");
        if (legalEntityId != null) {
            sql.append(" and i.legal_entity_id = :le");
        }
        if (employmentId != null) {
            sql.append(" and i.employment_id = :emp");
        }
        if (status != null) {
            sql.append(" and i.status = :status");
        }
        if (eventType != null) {
            sql.append(" and i.event_type = :type");
        }
        sql.append(" order by i.created_at desc, i.id desc limit :limit");
        var q = db.jdbc().sql(sql.toString()).param("t", tenant()).param("limit", limit);
        if (legalEntityId != null) {
            q = q.param("le", legalEntityId);
        }
        if (employmentId != null) {
            q = q.param("emp", employmentId);
        }
        if (status != null) {
            q = q.param("status", status);
        }
        if (eventType != null) {
            q = q.param("type", eventType);
        }
        return q.query(this::row).list();
    }

    /** The PENDING rows to retry (oldest first). */
    public List<Intake> pending(int limit) {
        return db.jdbc().sql(SELECT + " where i.tenant_id = :t and i.status = 'PENDING' order by i.created_at limit :l")
                .param("t", tenant()).param("l", limit).query(this::row).list();
    }

    public void outcome(UUID id, String status, UUID payPeriodId, LocalDate targetMonth, String appliedKind,
            UUID appliedRefId, String message) {
        db.jdbc().sql("""
                        update pay.people_event_intake
                           set status = :status, pay_period_id = :period, target_month = coalesce(:month, target_month),
                               applied_kind = :kind, applied_ref_id = :ref, message = :msg, attempts = attempts + 1,
                               updated_by = :by, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("status", status).param("period", payPeriodId).param("month", targetMonth)
                .param("kind", appliedKind).param("ref", appliedRefId).param("msg", message).param("by", actor())
                .param("t", tenant()).param("id", id).update();
    }

    private Intake row(ResultSet rs, int n) throws SQLException {
        OffsetDateTime created = rs.getObject("created_at", OffsetDateTime.class);
        OffsetDateTime updated = rs.getObject("updated_at", OffsetDateTime.class);
        String details = rs.getString("details");
        @SuppressWarnings("unchecked")
        Map<String, Object> map = details == null ? Map.of() : json.readValue(details, LinkedHashMap.class);
        return new Intake(rs.getObject("id", UUID.class), rs.getString("event_type"), rs.getString("source_key"),
                rs.getObject("source_ref_id", UUID.class), rs.getObject("employment_id", UUID.class),
                rs.getObject("person_id", UUID.class), rs.getObject("legal_entity_id", UUID.class),
                rs.getObject("effective_date", LocalDate.class), rs.getObject("target_month", LocalDate.class),
                rs.getBigDecimal("amount"), rs.getString("currency_code"), rs.getString("component_code"),
                rs.getString("reference_no"), rs.getString("action"), rs.getString("status"),
                rs.getObject("pay_period_id", UUID.class), rs.getString("applied_kind"),
                rs.getObject("applied_ref_id", UUID.class), rs.getString("message"), map, rs.getInt("attempts"),
                rs.getString("employee_no"), rs.getString("full_name"),
                created == null ? null : created.toInstant(), updated == null ? null : updated.toInstant(),
                rs.getInt("version"));
    }

    // ============================================================================================ periods

    /**
     * The period of the employment's ACTIVE pay group assignment that covers {@code date}, when it is OPEN and no
     * run of {@code runType} in it is submitted or later (its inputs would never be paid).
     */
    public Optional<Period> openPeriod(UUID employmentId, LocalDate date, String runType) {
        return db.jdbc().sql("""
                        select p.id, p.pay_group_id, p.period_month, p.period_start, p.period_end, p.status
                          from pay.pay_period p
                         where p.tenant_id = :t and p.period_start <= :d and p.period_end >= :d
                           and p.status = 'OPEN'
                           and p.pay_group_id = (select a.pay_group_id from pay.pay_group_assignment a
                                                  where a.tenant_id = :t and a.employment_id = :e
                                                    and a.status = 'ACTIVE' and a.valid_during @> cast(:d as date)
                                                  limit 1)
                           and not exists (select 1 from pay.payroll_run r
                                            where r.tenant_id = p.tenant_id and r.pay_period_id = p.id
                                              and r.run_type = :rt
                                              and r.status in ('SUBMITTED','APPROVED','PAID','CLOSED'))""")
                .param("t", tenant()).param("e", employmentId).param("d", date).param("rt", runType)
                .query((rs, n) -> new Period(rs.getObject("id", UUID.class), rs.getObject("pay_group_id", UUID.class),
                        rs.getObject("period_month", LocalDate.class), rs.getObject("period_start", LocalDate.class),
                        rs.getObject("period_end", LocalDate.class), rs.getString("status")))
                .optional();
    }

    // ============================================================================================ components

    /** {id, component_type, status} of an ACTIVE-or-not component by code. */
    public Optional<Object[]> component(String code) {
        return db.jdbc().sql("""
                        select id, component_type, status from pay.salary_component
                         where tenant_id = :t and code = :code""")
                .param("t", tenant()).param("code", code)
                .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3)})
                .optional();
    }

    /** A tenant DEDUCTION component created on first use (e.g. the training refund line). */
    public UUID ensureDeductionComponent(String code, String nameVi, String nameEn) {
        db.jdbc().sql("""
                        insert into pay.salary_component (tenant_id, code, name, name_en, component_type, created_by,
                               updated_by)
                        values (:t, :code, :name, :nameEn, 'DEDUCTION', :by, :by)
                        on conflict (tenant_id, code) do nothing""")
                .param("t", tenant()).param("code", code).param("name", nameVi).param("nameEn", nameEn)
                .param("by", actor()).update();
        return component(code).map(c -> (UUID) c[0]).orElseThrow();
    }

    // ============================================================================================ inputs

    /** A variable input carrying its People source (no batch: it is not part of a manual / imported batch). */
    public UUID insertInput(UUID payPeriodId, UUID employmentId, UUID componentId, BigDecimal qty, BigDecimal amount,
            LocalDate effectiveDate, String targetRunType, String sourceType, UUID sourceRefId) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into pay.variable_input (tenant_id, id, pay_period_id, employment_id, component_id, qty,
                               amount, effective_date, target_run_type, source_type, source_ref_id, created_by,
                               updated_by)
                        values (:t, :id, :p, :e, :c, :q, :amt, :d, :rt, :st, :sr, :by, :by)""")
                .param("t", tenant()).param("id", id).param("p", payPeriodId).param("e", employmentId)
                .param("c", componentId).param("q", qty).param("amt", amount).param("d", effectiveDate)
                .param("rt", targetRunType).param("st", sourceType).param("sr", sourceRefId).param("by", actor())
                .update();
        return id;
    }

    /** The People-sourced inputs of an intake (by source type and id), with their status and consuming run. */
    public List<Map<String, Object>> inputsOf(String sourceType, UUID sourceRefId) {
        return db.jdbc().sql("""
                        select v.id, c.code as component_code, v.amount, v.qty, v.status, v.target_run_type,
                               v.consumed_run_id, v.pay_period_id
                          from pay.variable_input v
                          join pay.salary_component c on c.tenant_id = v.tenant_id and c.id = v.component_id
                         where v.tenant_id = :t and v.source_type = :st and v.source_ref_id = :sr
                         order by v.created_at, v.id""")
                .param("t", tenant()).param("st", sourceType).param("sr", sourceRefId)
                .query((rs, n) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getObject("id", UUID.class));
                    m.put("componentCode", rs.getString("component_code"));
                    m.put("amount", rs.getBigDecimal("amount"));
                    m.put("qty", rs.getBigDecimal("qty"));
                    m.put("status", rs.getString("status"));
                    m.put("targetRunType", rs.getString("target_run_type"));
                    m.put("consumedRunId", rs.getObject("consumed_run_id", UUID.class));
                    m.put("payPeriodId", rs.getObject("pay_period_id", UUID.class));
                    return m;
                }).list();
    }

    // ============================================================================================ trace

    /**
     * The People sources of the variable inputs and deduction orders of the employments in a period, per employment
     * and component code: [{"type": source_type, "id": source_ref_id}] (traceability on the result line).
     */
    public Map<UUID, Map<String, List<Map<String, Object>>>> sources(UUID payPeriodId, LocalDate periodMonth,
            String runType, Collection<UUID> employmentIds) {
        Map<UUID, Map<String, List<Map<String, Object>>>> out = new LinkedHashMap<>();
        if (employmentIds.isEmpty()) {
            return out;
        }
        db.jdbc().sql("""
                        select v.employment_id, c.code, v.source_type, v.source_ref_id
                          from pay.variable_input v
                          join pay.salary_component c on c.tenant_id = v.tenant_id and c.id = v.component_id
                         where v.tenant_id = :t and v.pay_period_id = :p and v.target_run_type = :rt
                           and v.status in ('ACTIVE','CONSUMED') and v.source_ref_id is not null
                           and v.employment_id in (:emps)
                        union all
                        select o.employment_id, c.code, o.source_type, o.source_ref_id
                          from pay.deduction_order o
                          join pay.salary_component c on c.tenant_id = o.tenant_id and c.id = o.component_id
                         where o.tenant_id = :t and o.source_ref_id is not null and o.source_type like 'people.%'
                           and o.status in ('ACTIVE','COMPLETED') and o.from_month <= :m
                           and o.employment_id in (:emps)
                         order by 1, 2, 3, 4""")
                .param("t", tenant()).param("p", payPeriodId).param("rt", runType).param("m", periodMonth)
                .param("emps", employmentIds)
                .query((rs, n) -> {
                    Map<String, Object> ref = new LinkedHashMap<>();
                    ref.put("type", rs.getString(3));
                    ref.put("id", rs.getObject(4, UUID.class).toString());
                    List<Map<String, Object>> list = out.computeIfAbsent(rs.getObject(1, UUID.class),
                            k -> new LinkedHashMap<>()).computeIfAbsent(rs.getString(2), k -> new java.util.ArrayList<>());
                    if (!list.contains(ref)) {
                        list.add(ref);
                    }
                    return null;
                }).list();
        return out;
    }
}
