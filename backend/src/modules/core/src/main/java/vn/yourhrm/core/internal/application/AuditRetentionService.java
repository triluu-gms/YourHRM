package vn.yourhrm.core.internal.application;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.SecurityEvent;
import vn.yourhrm.core.api.AuditLog.SecurityEventType;
import vn.yourhrm.core.internal.infra.CoreJson;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.legal.LegalParameters;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Audit retention per category with legal floors the tenant cannot lower (BR-CORE-094; BR-SAAS-085, BR-PAY-123,
 * NFR-ATT-007): SECURITY (security events, role / grant / user changes, support access: floor
 * {@code RETENTION.AUDIT_SECURITY_YEARS}, BRD ≥ 2 years), PAYROLL_ACCOUNTING (payroll module events:
 * {@code RETENTION.ACCOUNTING_DOCUMENT_YEARS}, BRD ≥ 10 years) and GENERAL ({@code RETENTION.AUDIT_GENERAL_YEARS}).
 * All floors come from the Legal Parameter Service [verify-legal]; a floor the pack does not define leaves the category
 * unresolved and its events are kept (fail closed). A tenant may only lengthen a period.
 *
 * <p>Purge ({@link #purgeExpired}, sealer task): audit events are never deleted row by row. A monthly partition of
 * {@code audit.audit_event} leaves only when, for every tenant and category in it, its end + the period in force is
 * past; {@code audit.purge_partition} re-checks that plan, logs one {@code audit.retention_purge_log} row per tenant
 * (counts, sequence range, chain boundary hash) and drops the partition. Each tenant also gets the security event
 * {@code AUDIT_RETENTION_PURGED} (BR-CORE-094: "the purge after retention is logged").
 */
@Service
public class AuditRetentionService {

    private static final Logger log = LoggerFactory.getLogger(AuditRetentionService.class);

    /** A retention category and the Legal Parameter Service key of its floor (years) [verify-legal]. */
    public record Category(String code, String floorKey, String descriptionVi, String descriptionEn) {
    }

    public static final List<Category> CATEGORIES = List.of(
            new Category("SECURITY", "RETENTION.AUDIT_SECURITY_YEARS",
                    "Sự kiện bảo mật, thay đổi vai trò / quyền / người dùng, truy cập hỗ trợ",
                    "Security events, role / grant / user changes, support access"),
            new Category("PAYROLL_ACCOUNTING", "RETENTION.ACCOUNTING_DOCUMENT_YEARS",
                    "Sự kiện liên quan đến lương và kế toán", "Payroll and accounting events"),
            new Category("GENERAL", "RETENTION.AUDIT_GENERAL_YEARS",
                    "Các thay đổi dữ liệu khác", "Other data changes"));

    /**
     * The policy of a category for the current tenant.
     *
     * @param floorYears     legal floor (null = the pack does not define it: unresolved, kept)
     * @param tenantYears    the tenant's own period, or null (= the floor)
     * @param effectiveYears the period in force (null = unresolved)
     */
    public record Policy(String category, String floorKey, Integer floorYears, Long floorPackVersion,
            Integer tenantYears, Integer effectiveYears, boolean resolved, String descriptionVi,
            String descriptionEn, Instant updatedAt, UUID updatedBy) {
    }

    public record PurgeLogEntry(UUID id, String partitionName, Instant periodFrom, Instant periodTo, long eventCount,
            Long minSeq, Long maxSeq, Map<String, Object> categories, Instant purgedAt) {
    }

    /** A partition considered by a purge run and what happened to it. */
    public record PartitionDecision(String partition, Instant from, Instant to, String outcome, String reason,
            long purgedEvents) {
    }

    private final JdbcClient jdbc;
    private final LegalParameters legal;
    private final BusinessClock clock;
    private final AuditLog auditLog;
    private final CoreJson json;
    private final TransactionTemplate tx;

    public AuditRetentionService(JdbcClient jdbc, LegalParameters legal, BusinessClock clock, AuditLog auditLog,
            CoreJson json, PlatformTransactionManager txManager) {
        this.jdbc = jdbc;
        this.legal = legal;
        this.clock = clock;
        this.auditLog = auditLog;
        this.json = json;
        this.tx = new TransactionTemplate(txManager);
    }

    // ------------------------------------------------------------------------------------------ tenant policy

    @Transactional(readOnly = true)
    public List<Policy> policies() {
        UUID tenant = TenantContext.current().tenantId();
        record Setting(int years, Instant at, UUID by) {
        }
        Map<String, Setting> settings = new LinkedHashMap<>();
        jdbc.sql("select category, retention_years, updated_at, updated_by from audit.retention_setting where tenant_id = :t")
                .param("t", tenant)
                .query((rs, n) -> settings.put(rs.getString(1), new Setting(rs.getInt(2),
                        rs.getObject(3, OffsetDateTime.class).toInstant(), rs.getObject(4, UUID.class))))
                .list();
        LocalDate today = clock.today();
        List<Policy> out = new ArrayList<>();
        for (Category c : CATEGORIES) {
            Optional<LegalParameters.Value> floor = legal.value(c.floorKey(), LegalParameters.Scope.tenant(), today);
            Integer floorYears = floor.map(LegalParameters.Value::asInt).orElse(null);
            Setting s = settings.get(c.code());
            Integer tenantYears = s == null ? null : s.years();
            Integer effective = floorYears == null ? null
                    : tenantYears == null ? floorYears : Math.max(tenantYears, floorYears);
            out.add(new Policy(c.code(), c.floorKey(), floorYears, floor.map(LegalParameters.Value::packVersion)
                    .orElse(null), tenantYears, effective, floorYears != null, c.descriptionVi(), c.descriptionEn(),
                    s == null ? null : s.at(), s == null ? null : s.by()));
        }
        return out;
    }

    /** Sets the tenant's period of {@code category}; refused below the legal floor or while the floor is unknown. */
    @Transactional
    public Policy update(String category, int years) {
        Category c = CATEGORIES.stream().filter(x -> x.code().equals(category)).findFirst()
                .orElseThrow(() -> ApiException.unprocessable("unknown-category", "Unknown audit category " + category));
        if (years < 1 || years > 100) {
            throw ApiException.unprocessable("invalid-years", "1 <= years <= 100");
        }
        LegalParameters.Value floor = legal.value(c.floorKey(), LegalParameters.Scope.tenant(), clock.today())
                .orElseThrow(() -> ApiException.unprocessable("legal-floor-unavailable",
                        "The legal floor " + c.floorKey() + " is not defined by the legal pack; the period cannot be set"));
        if (years < floor.asInt()) {
            throw ApiException.unprocessable("below-legal-floor", "The legal floor of " + category + " is "
                    + floor.asInt() + " years", Map.of("floorYears", floor.asInt()));
        }
        TenantContext ctx = TenantContext.current();
        jdbc.sql("""
                insert into audit.retention_setting (tenant_id, category, retention_years, floor_years,
                       floor_pack_version, updated_at, updated_by)
                values (:t, :c, :y, :f, :pv, now(), :by)
                on conflict (tenant_id, category) do update
                   set retention_years = excluded.retention_years, floor_years = excluded.floor_years,
                       floor_pack_version = excluded.floor_pack_version, updated_at = now(),
                       updated_by = excluded.updated_by""")
                .param("t", ctx.tenantId()).param("c", category).param("y", years).param("f", floor.asInt())
                .param("pv", floor.packVersion()).param("by", ctx.userAccountId())
                .update();
        return policies().stream().filter(p -> p.category().equals(category)).findFirst().orElseThrow();
    }

    @Transactional(readOnly = true)
    public List<PurgeLogEntry> purgeLog() {
        return jdbc.sql("""
                select id, partition_name, period_from, period_to, event_count, min_seq, max_seq, categories::text,
                       purged_at
                  from audit.retention_purge_log where tenant_id = :t order by period_from desc""")
                .param("t", TenantContext.current().tenantId())
                .query((rs, n) -> new PurgeLogEntry(rs.getObject(1, UUID.class), rs.getString(2),
                        rs.getObject(3, OffsetDateTime.class).toInstant(), rs.getObject(4, OffsetDateTime.class).toInstant(),
                        rs.getLong(5), (Long) rs.getObject(6), (Long) rs.getObject(7), json.map(rs.getString(8)),
                        rs.getObject(9, OffsetDateTime.class).toInstant()))
                .list();
    }

    // ---------------------------------------------------------------------------------------------- purge job

    /**
     * Purges every partition of {@code audit.audit_event} that is past retention for all its tenants and categories,
     * on the sealer connection. Partitions ending in the last {@code minAgeYears} (the smallest floor seen) are not even
     * considered. Returns a decision per considered partition.
     */
    public List<PartitionDecision> purgeExpired(JdbcTemplate sealer) {
        LocalDate today = clock.today();
        record Part(String name, Instant from, Instant to) {
        }
        List<Part> parts = new ArrayList<>();
        sealer.query("""
                select relname, (regexp_match(b, 'FROM \\(''([^'']+)''\\)'))[1]::timestamptz,
                       (regexp_match(b, 'TO \\(''([^'']+)''\\)'))[1]::timestamptz
                  from (select c.relname, pg_get_expr(c.relpartbound, c.oid) as b
                          from pg_inherits i join pg_class c on c.oid = i.inhrelid
                         where i.inhparent = 'audit.audit_event'::regclass) p
                 order by relname""", rs -> {
            if (rs.getObject(2) != null && rs.getObject(3) != null) {
                parts.add(new Part(rs.getString(1), rs.getObject(2, OffsetDateTime.class).toInstant(),
                        rs.getObject(3, OffsetDateTime.class).toInstant()));
            }
        });
        List<PartitionDecision> out = new ArrayList<>();
        Instant oneYearAgo = today.minusYears(1).atStartOfDay().toInstant(ZoneOffset.UTC);
        for (Part p : parts) {
            if (p.to().isAfter(oneYearAgo)) {
                continue; // no floor is shorter than a year: not worth a scan
            }
            out.add(decide(sealer, p.name(), p.from(), p.to(), today));
        }
        return out;
    }

    private PartitionDecision decide(JdbcTemplate sealer, String name, Instant from, Instant to, LocalDate today) {
        record Present(UUID tenant, String category, long events) {
        }
        List<Present> present = sealer.query("""
                select tenant_id, audit.event_category(object_schema, object_type), count(*)
                  from audit.audit_event where occurred_at >= ? and occurred_at < ?
                 group by 1, 2""", (rs, n) -> new Present(rs.getObject(1, UUID.class), rs.getString(2), rs.getLong(3)),
                java.sql.Timestamp.from(from), java.sql.Timestamp.from(to));
        if (present.isEmpty()) {
            return dropEmpty(sealer, name, from, to);
        }
        LocalDate end = to.atOffset(ZoneOffset.UTC).toLocalDate();
        Map<String, Map<String, Integer>> plan = new LinkedHashMap<>();
        for (UUID tenant : present.stream().map(Present::tenant).distinct().toList()) {
            List<Policy> policies;
            try {
                policies = TenantContext.callWith(new TenantContext(tenant, null, "audit-retention", null, null),
                        () -> tx.execute(s -> policies()));
            } catch (Exception e) {
                return new PartitionDecision(name, from, to, "ERROR", "policy of tenant " + tenant + ": " + e, 0);
            }
            Map<String, Integer> years = new LinkedHashMap<>();
            for (Present pr : present.stream().filter(x -> x.tenant().equals(tenant)).toList()) {
                Policy pol = policies.stream().filter(x -> x.category().equals(pr.category())).findFirst().orElse(null);
                if (pol == null || pol.effectiveYears() == null) {
                    return new PartitionDecision(name, from, to, "RETAINED",
                            "legal floor of " + pr.category() + " unresolved (tenant " + tenant + ")", 0);
                }
                if (end.plusYears(pol.effectiveYears()).isAfter(today)) {
                    return new PartitionDecision(name, from, to, "RETAINED", pr.category() + " kept "
                            + pol.effectiveYears() + " years (tenant " + tenant + ")", 0);
                }
                years.put(pr.category(), pol.effectiveYears());
            }
            plan.put(tenant.toString(), years);
        }
        Long purged = sealer.queryForObject("select audit.purge_partition(?, cast(? as jsonb))", Long.class, name,
                json.write(Map.of("tenants", plan)));
        log.info("Audit partition {} purged after retention: {} events of {} tenants", name, purged, plan.size());
        for (Map.Entry<String, Map<String, Integer>> e : plan.entrySet()) {
            UUID tenant = UUID.fromString(e.getKey());
            long events = present.stream().filter(x -> x.tenant().equals(tenant)).mapToLong(Present::events).sum();
            try {
                Map<String, String> details = new LinkedHashMap<>();
                details.put("partition", name);
                details.put("periodFrom", from.toString());
                details.put("periodTo", to.toString());
                details.put("events", String.valueOf(events));
                e.getValue().forEach((k, v) -> details.put("years." + k, String.valueOf(v)));
                auditLog.recordSecurityEvent(new SecurityEvent(tenant, SecurityEventType.AUDIT_RETENTION_PURGED, null,
                        null, null, null, null, details));
            } catch (RuntimeException ex) {
                log.error("Recording the audit purge of partition {} for tenant {} failed", name, tenant, ex);
            }
        }
        return new PartitionDecision(name, from, to, "PURGED", null, purged == null ? 0 : purged);
    }

    private PartitionDecision dropEmpty(JdbcTemplate sealer, String name, Instant from, Instant to) {
        Long purged = sealer.queryForObject("select audit.purge_partition(?, cast(? as jsonb))", Long.class, name,
                "{\"tenants\": {}}");
        return new PartitionDecision(name, from, to, "PURGED", "empty", purged == null ? 0 : purged);
    }
}
