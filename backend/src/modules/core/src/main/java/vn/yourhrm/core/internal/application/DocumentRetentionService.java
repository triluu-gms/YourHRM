package vn.yourhrm.core.internal.application;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.core.api.DocumentRetention;
import vn.yourhrm.core.api.Settings;
import vn.yourhrm.core.internal.infra.AuditWriter;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.legal.LegalParameters;
import vn.yourhrm.shared.common.privacy.RetentionPolicies;
import vn.yourhrm.shared.common.storage.ObjectStorage;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Document archive and deletion by retention class, legal hold (BR-CORE-104).
 *
 * <p>Each retention class keeps its documents for the years of the legal parameter {@code RETENTION.<CLASS>_YEARS}
 * ([verify-legal]; payroll and tax documents use the payroll keys) counted from the anchor: the employment end for
 * {@code EMPLOYEE_FILE} and candidate files (set by the owner module through {@link DocumentRetention}, else unknown),
 * the anchor date or the creation date for every other class. An unresolved parameter or an unknown anchor leaves the
 * due date empty: the document is kept (fail closed). CORE-P2-26: the tenant's own period for the class in the SaaS
 * retention register ({@code saas.retention_policy}, data category = retention class, C-26 {@link RetentionPolicies})
 * replaces the legal floor when it is LONGER; a shorter or equal one is ignored and logged (the floor is a minimum). The
 * daily job per tenant recomputes due dates, archives ACTIVE documents older than the tenant setting
 * {@code core.document.archive_after_months} (0 = off), and purges due documents that are not on
 * legal hold: every version's object is deleted from storage, the row becomes PURGED (metadata kept) and a
 * {@code PURGE} audit event is written. A legal hold blocks purge until released; both are audited with a reason.
 */
@Service
public class DocumentRetentionService implements DocumentRetention {

    private static final Logger log = LoggerFactory.getLogger(DocumentRetentionService.class);
    static final Set<String> EVENT_ANCHORED = Set.of("EMPLOYEE_FILE", "CANDIDATE_FILE", "CANDIDATE_SENSITIVE");
    private static final Map<String, String> KEYS = Map.of(
            "PAYROLL_RECORDS", "RETENTION.PAYROLL_RECORD_YEARS",
            "TAX_DECLARATION", "RETENTION.TAX_RETURN_YEARS");
    private static final int PURGE_BATCH = 500;

    /**
     * @param years           the legal floor in years (null = unresolved: documents are kept)
     * @param retentionMonths the period applied (the tenant override when longer than the floor), null = kept
     * @param source          LEGAL_FLOOR or TENANT_OVERRIDE (null when unresolved)
     * @param overrideMonths  the tenant's period in the SaaS register, null = none
     * @param overrideIgnored true when the tenant's period is not longer than the floor (CORE-P2-26)
     */
    public record Policy(String retentionClass, String paramKey, String anchor, Integer years, boolean resolved,
            long documents, long onHold, long due, Long retentionMonths, String source, Long overrideMonths,
            boolean overrideIgnored) {
    }

    /** The period applied to a class. */
    record Retention(Integer floorYears, Long months, String source, Long overrideMonths, boolean overrideIgnored) {
    }

    public static final String LEGAL_FLOOR = "LEGAL_FLOOR";
    public static final String TENANT_OVERRIDE = "TENANT_OVERRIDE";

    public record DueDocument(UUID id, String title, String documentTypeCode, String retentionClass,
            LocalDate anchorDate, Instant dueAt, boolean legalHold, String status) {
    }

    public record RunResult(int dueDatesChanged, int archived, int purged, int failed, int heldBack) {
    }

    private final JdbcClient jdbc;
    private final LegalParameters legal;
    private final BusinessClock clock;
    private final AuditWriter audit;
    private final ObjectProvider<ObjectStorage> storage;
    private final TransactionTemplate tx;
    private final CoreUserLifecycleJob tenants;
    private final ObjectProvider<RetentionPolicies> overrides;
    private final Settings settings;

    public DocumentRetentionService(JdbcClient jdbc, LegalParameters legal, BusinessClock clock, AuditWriter audit,
            ObjectProvider<ObjectStorage> storage, PlatformTransactionManager txManager, CoreUserLifecycleJob tenants,
            ObjectProvider<RetentionPolicies> overrides, Settings settings) {
        this.jdbc = jdbc;
        this.legal = legal;
        this.clock = clock;
        this.audit = audit;
        this.storage = storage;
        this.tx = new TransactionTemplate(txManager);
        this.tenants = tenants;
        this.overrides = overrides;
        this.settings = settings;
    }

    static String paramKey(String retentionClass) {
        return KEYS.getOrDefault(retentionClass, "RETENTION." + retentionClass + "_YEARS");
    }

    static String anchor(String retentionClass) {
        return EVENT_ANCHORED.contains(retentionClass) ? "EVENT_DATE" : "RECORD_DATE";
    }

    private Optional<Integer> years(String retentionClass) {
        try {
            return legal.value(paramKey(retentionClass), LegalParameters.Scope.tenant(), clock.today())
                    .map(LegalParameters.Value::asInt).filter(y -> y > 0);
        } catch (RuntimeException e) {
            log.warn("Retention years of class {} unresolved: {}", retentionClass, e.toString());
            return Optional.empty();
        }
    }

    /**
     * CORE-P2-26: the legal floor, then the tenant's override from the SaaS register when it is longer. Without a floor
     * the documents are kept whatever the override says (nothing proves the override is not shorter than the law).
     */
    Retention retention(String retentionClass) {
        Integer floor = years(retentionClass).orElse(null);
        Long overrideMonths = null;
        RetentionPolicies port = overrides.getIfAvailable();
        if (port != null) {
            try {
                overrideMonths = port.tenantOverride(retentionClass)
                        .map(RetentionPolicies.TenantPeriod::totalMonthsRoundedUp).orElse(null);
            } catch (RuntimeException e) {
                log.warn("Tenant retention override of class {} unreadable; the legal floor applies: {}",
                        retentionClass, e.toString());
            }
        }
        if (floor == null) {
            return new Retention(null, null, null, overrideMonths, false);
        }
        long floorMonths = floor * 12L;
        if (overrideMonths != null && overrideMonths > floorMonths) {
            return new Retention(floor, overrideMonths, TENANT_OVERRIDE, overrideMonths, false);
        }
        if (overrideMonths != null) {
            log.warn("Tenant {} retention override of class {} ({} months) is not longer than the legal floor ({} years);"
                    + " ignored", TenantContext.current().tenantId(), retentionClass, overrideMonths, floor);
        }
        return new Retention(floor, floorMonths, LEGAL_FLOOR, overrideMonths, overrideMonths != null);
    }

    /** The classes used by the tenant's documents with their resolved years and counts. */
    @Transactional(readOnly = true)
    public List<Policy> policies() {
        List<Policy> out = new ArrayList<>();
        jdbc.sql("""
                select retention_class, count(*), count(*) filter (where legal_hold),
                       count(*) filter (where retention_due_at <= now() and not legal_hold)
                  from core.document where status <> 'PURGED' group by retention_class order by retention_class""")
                .query(rs -> {
                    String c = rs.getString(1);
                    Retention r = retention(c);
                    out.add(new Policy(c, paramKey(c), anchor(c), r.floorYears(), r.floorYears() != null,
                            rs.getLong(2), rs.getLong(3), rs.getLong(4), r.months(), r.source(), r.overrideMonths(),
                            r.overrideIgnored()));
                });
        return out;
    }

    /** Documents due within {@code withinDays} days (or overdue), soonest first. */
    @Transactional(readOnly = true)
    public List<DueDocument> due(int withinDays, int limit) {
        if (withinDays < 0 || withinDays > 3660 || limit < 1 || limit > 500) {
            throw ApiException.unprocessable("invalid-range", "0 <= withinDays <= 3660, 1 <= limit <= 500");
        }
        return jdbc.sql("""
                select id, title, document_type_code, retention_class, retention_anchor_date, retention_due_at,
                       legal_hold, status
                  from core.document
                 where status <> 'PURGED' and retention_due_at is not null
                   and retention_due_at < now() + make_interval(days => :d)
                 order by retention_due_at limit :n""")
                .param("d", withinDays).param("n", limit)
                .query((rs, n) -> new DueDocument(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getObject(5, LocalDate.class),
                        rs.getObject(6, OffsetDateTime.class).toInstant(), rs.getBoolean(7), rs.getString(8)))
                .list();
    }

    @Override
    @Transactional
    public int anchorSubject(UUID subjectPersonId, String retentionClass, LocalDate anchorDate) {
        List<UUID> ids = jdbc.sql("""
                update core.document set retention_anchor_date = :a, updated_at = now()
                 where subject_person_id = :p and retention_class = :c and status <> 'PURGED'
                   and retention_anchor_date is distinct from :a
                returning id""")
                .param("a", anchorDate).param("p", subjectPersonId).param("c", retentionClass)
                .query(UUID.class).list();
        if (!ids.isEmpty()) {
            recompute(retentionClass, ids);
        }
        return ids.size();
    }

    /** Sets (or clears) the anchor of one document (admin correction) and recomputes its due date. */
    @Transactional
    public DueDocument setAnchor(UUID documentId, LocalDate anchorDate) {
        String c = requireDocument(documentId);
        jdbc.sql("update core.document set retention_anchor_date = :a, updated_at = now(), updated_by = :u where id = :id")
                .param("a", anchorDate).param("u", TenantContext.current().userAccountId()).param("id", documentId)
                .update();
        recompute(c, List.of(documentId));
        return dueOf(documentId);
    }

    @Transactional
    public DueDocument legalHold(UUID documentId, String reason) {
        requireReason(reason);
        requireDocument(documentId);
        jdbc.sql("""
                update core.document set legal_hold = true, legal_hold_reason = :r, legal_hold_set_by = :u,
                       legal_hold_set_at = now(), updated_at = now(), updated_by = :u
                 where id = :id""")
                .param("r", reason.strip()).param("u", TenantContext.current().userAccountId())
                .param("id", documentId).update();
        audit.append(AuditWriter.Event.ofCurrentActor("LEGAL_HOLD", "core", "document", documentId, null,
                Map.of("reason", reason.strip()), false));
        return dueOf(documentId);
    }

    @Transactional
    public DueDocument releaseHold(UUID documentId, String reason) {
        requireReason(reason);
        requireDocument(documentId);
        int n = jdbc.sql("""
                update core.document set legal_hold = false, legal_hold_reason = null, legal_hold_set_by = null,
                       legal_hold_set_at = null, updated_at = now(), updated_by = :u
                 where id = :id and legal_hold""")
                .param("u", TenantContext.current().userAccountId()).param("id", documentId).update();
        if (n == 0) {
            throw ApiException.conflict("not-on-hold", "The document is not on legal hold");
        }
        audit.append(AuditWriter.Event.ofCurrentActor("LEGAL_HOLD_RELEASE", "core", "document", documentId, null,
                Map.of("reason", reason.strip()), false));
        return dueOf(documentId);
    }

    /** The daily run of every tenant (scheduled task). */
    public Map<UUID, RunResult> runAllTenants() {
        Map<UUID, RunResult> out = new LinkedHashMap<>();
        for (UUID tenant : tenants.runnableTenants()) {
            try {
                out.put(tenant, TenantContext.callWith(new TenantContext(tenant, null, "document-retention", null, null),
                        this::runTenant));
            } catch (Exception e) {
                log.error("Document retention of tenant {} failed", tenant, e);
            }
        }
        return out;
    }

    /** One tenant's run, in its context: due dates, archive, purge (each purge in its own transaction). */
    public RunResult runTenant() {
        Integer changed = tx.execute(s -> recomputeAll());
        long archiveAfterMonths = archiveAfterMonths();
        Integer archived = archiveAfterMonths <= 0 ? 0 : tx.execute(s -> jdbc.sql("""
                update core.document set status = 'ARCHIVED', archived_at = now(), updated_at = now()
                 where status = 'ACTIVE' and created_at < now() - make_interval(months => :m)""")
                .param("m", Math.toIntExact(archiveAfterMonths)).update());
        Integer heldBack = tx.execute(s -> jdbc.sql("""
                select count(*) from core.document
                 where status <> 'PURGED' and legal_hold and retention_due_at <= now()""").query(Integer.class).single());
        List<UUID> due = tx.execute(s -> jdbc.sql("""
                select id from core.document
                 where status <> 'PURGED' and not legal_hold and retention_due_at <= now()
                 order by retention_due_at limit :n""").param("n", PURGE_BATCH).query(UUID.class).list());
        int purged = 0;
        int failed = 0;
        for (UUID id : due) {
            try {
                if (Boolean.TRUE.equals(tx.execute(s -> purge(id)))) {
                    purged++;
                }
            } catch (RuntimeException e) {
                failed++;
                log.error("Purging document {} of tenant {} failed: {}", id, TenantContext.current().tenantId(),
                        e.toString());
            }
        }
        RunResult r = new RunResult(changed == null ? 0 : changed, archived == null ? 0 : archived, purged, failed,
                heldBack == null ? 0 : heldBack);
        if (r.purged() + r.archived() + r.failed() > 0) {
            log.info("Document retention of tenant {}: {}", TenantContext.current().tenantId(), r);
        }
        return r;
    }

    /** CORE-P2-26: the tenant setting {@code core.document.archive_after_months} (0 = no archiving). */
    long archiveAfterMonths() {
        return settings.longValue(CoreSettings.DOCUMENT_ARCHIVE_AFTER_MONTHS, Settings.Scope.tenant(), clock.today());
    }

    /** In a transaction: deletes the objects of every version, then marks the document PURGED (re-checked). */
    private boolean purge(UUID id) {
        Map<String, Object> d = jdbc.sql("""
                select retention_class, retention_due_at, legal_hold, status, legal_entity_id, owner_module
                  from core.document where id = :id for update""").param("id", id).query().singleRow();
        if (Boolean.TRUE.equals(d.get("legal_hold")) || "PURGED".equals(d.get("status"))) {
            return false;
        }
        ObjectStorage store = storage.getIfAvailable();
        if (store == null) {
            throw new IllegalStateException("object storage unavailable");
        }
        UUID tenant = TenantContext.current().tenantId();
        List<String> keys = jdbc.sql("select object_key from core.document_version where document_id = :id")
                .param("id", id).query(String.class).list();
        for (String key : keys) {
            store.delete(tenant, key);
        }
        jdbc.sql("""
                update core.document set status = 'PURGED', purged_at = now(), updated_at = now() where id = :id""")
                .param("id", id).update();
        audit.append(new AuditWriter.Event(tenant, "SYSTEM", null, null, null, "PURGE", "core", "document", id,
                (UUID) d.get("legal_entity_id"), Map.of("retentionClass", String.valueOf(d.get("retention_class")),
                "dueAt", String.valueOf(d.get("retention_due_at")), "objects", String.valueOf(keys.size())), false));
        return true;
    }

    /** Recomputes the due dates of every class of the tenant; returns the number of rows changed. */
    int recomputeAll() {
        List<String> classes = jdbc.sql("select distinct retention_class from core.document where status <> 'PURGED'")
                .query(String.class).list();
        int n = 0;
        for (String c : classes) {
            n += recompute(c, null);
        }
        return n;
    }

    private int recompute(String retentionClass, List<UUID> only) {
        Long m = retention(retentionClass).months();
        boolean eventAnchored = EVENT_ANCHORED.contains(retentionClass);
        return jdbc.sql("""
                update core.document d
                   set retention_due_at = x.due
                  from (select id,
                               case when cast(:m as int) is null then null
                                    when :event and retention_anchor_date is null then null
                                    else (coalesce(retention_anchor_date, (created_at at time zone 'Asia/Ho_Chi_Minh')::date)
                                          + make_interval(months => cast(:m as int)))::timestamp
                                         at time zone 'Asia/Ho_Chi_Minh'
                               end as due
                          from core.document
                         where retention_class = :c and status <> 'PURGED'
                           and (cast(:all as boolean) or id = any(cast(:ids as uuid[])))) x
                 where d.id = x.id and d.retention_due_at is distinct from x.due""")
                .param("m", m == null ? null : Math.toIntExact(m)).param("event", eventAnchored).param("c", retentionClass)
                .param("all", only == null).param("ids", only == null ? new UUID[0] : only.toArray(UUID[]::new))
                .update();
    }

    private String requireDocument(UUID id) {
        return jdbc.sql("select retention_class from core.document where id = :id and status <> 'PURGED'")
                .param("id", id).query(String.class).optional()
                .orElseThrow(() -> ApiException.notFound("Document", id));
    }

    private DueDocument dueOf(UUID id) {
        return jdbc.sql("""
                select id, title, document_type_code, retention_class, retention_anchor_date, retention_due_at,
                       legal_hold, status from core.document where id = :id""").param("id", id)
                .query((rs, n) -> new DueDocument(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getObject(5, LocalDate.class),
                        Optional.ofNullable(rs.getObject(6, OffsetDateTime.class)).map(OffsetDateTime::toInstant)
                                .orElse(null), rs.getBoolean(7), rs.getString(8)))
                .single();
    }

    private static void requireReason(String reason) {
        if (reason == null || reason.isBlank() || reason.length() > 1000) {
            throw ApiException.unprocessable("reason-required", "A reason (at most 1000 characters) is required");
        }
    }
}
