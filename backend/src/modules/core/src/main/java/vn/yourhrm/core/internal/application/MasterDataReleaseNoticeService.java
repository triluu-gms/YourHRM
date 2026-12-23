package vn.yourhrm.core.internal.application;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.core.api.CoreEvents.MasterDataReleased;
import vn.yourhrm.core.api.CorePermissions;
import vn.yourhrm.core.api.Notifications;
import vn.yourhrm.core.api.RetiredMasterDataReferences;
import vn.yourhrm.core.api.RetiredMasterDataReferences.Reference;
import vn.yourhrm.core.internal.infra.CoreJson;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Master-data change distribution (BR-CORE-087): every tenant gets one notice per loaded release, with the list of its
 * records that still use a value the release retired (Core's own and other modules' through
 * {@link RetiredMasterDataReferences}), and an in-app / e-mail notification to the users with
 * {@code core.master_data_release.view}. CORE-P2-28: when {@code core.MasterDataReleased} is published, one job per
 * tenant is queued on the job queue (retried per tenant, see {@link #onReleased}); the daily catch-up task still
 * announces whatever is missing (a failure, a node restart); idempotent per (tenant, release).
 */
@Service
public class MasterDataReleaseNoticeService {

    private static final Logger log = LoggerFactory.getLogger(MasterDataReleaseNoticeService.class);
    private static final int MAX_REFERENCES = 1000;

    public record ReleaseView(long releaseNo, String title, List<String> datasets, LocalDate effectiveDate,
            Instant publishedAt, Map<String, Integer> changeCounts, Integer retiredReferenceCount,
            Instant notifiedAt, Instant acknowledgedAt) {
    }

    public record Change(String dataset, String itemCode, String changeType, String label, String replacedBy) {
    }

    public record ReleaseDetail(ReleaseView release, List<Change> changes, List<Map<String, Object>> retiredReferences) {
    }

    private final JdbcClient jdbc;
    private final TransactionTemplate newTx;
    private final List<RetiredMasterDataReferences> finders;
    private final Notifications notifications;
    private final CoreUserLifecycleJob tenants;
    private final CoreJson json;

    public MasterDataReleaseNoticeService(JdbcClient jdbc, PlatformTransactionManager txManager,
            List<RetiredMasterDataReferences> finders, Notifications notifications, CoreUserLifecycleJob tenants,
            CoreJson json) {
        this.jdbc = jdbc;
        this.newTx = new TransactionTemplate(txManager);
        this.newTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.finders = List.copyOf(finders);
        this.notifications = notifications;
        this.tenants = tenants;
        this.json = json;
    }

    /**
     * After a release is loaded (the loader publishes after its commit). CORE-P2-28: the notices are no longer built
     * here, one tenant after the other; each tenant gets one job instead, retried on its own: a
     * {@value #NOTICE_REQUESTED} row in {@code core.outbox_event} that the Phase-1 bus turns into one {@code bus.Deliver}
     * job ({@code saas.job}, back-off, DEAD after the last attempt, replayable by operations) for consumer
     * {@link MasterDataReleaseNoticeConsumer}. A tenant missed here (failure, restart) is left to the daily catch-up.
     */
    @EventListener
    public void onReleased(MasterDataReleased event) {
        try {
            int n = enqueue(event.releaseNo());
            log.info("Master-data release {}: notice jobs queued for {} tenants", event.releaseNo(), n);
        } catch (RuntimeException e) {
            log.error("Queueing master-data release {} notices failed; the daily catch-up retries", event.releaseNo(), e);
        }
    }

    /** Tenant event type of a notice job (CORE-P2-28); payload {@code {"releaseNo": n}}. */
    public static final String NOTICE_REQUESTED = "core.MasterDataReleaseNoticeRequested";

    /**
     * Queues one notice job per runnable tenant that has neither a notice nor a queued job for {@code releaseNo};
     * returns the number queued. Each tenant in its own short transaction (RLS on the outbox).
     */
    public int enqueue(long releaseNo) {
        UUID aggregate = releaseAggregateId(releaseNo);
        int queued = 0;
        for (UUID tenant : tenants.runnableTenants()) {
            try {
                Boolean done = TenantContext.callWith(new TenantContext(tenant, null, "master-data-release", null, null),
                        () -> newTx.execute(s -> {
                            boolean known = jdbc.sql("""
                                            select exists (select 1 from core.master_data_release_notice where release_no = :n)
                                                or exists (select 1 from core.outbox_event
                                                            where event_type = :type and aggregate_id = :agg)""")
                                    .param("n", releaseNo).param("type", NOTICE_REQUESTED).param("agg", aggregate)
                                    .query(Boolean.class).single();
                            if (known) {
                                return false;
                            }
                            jdbc.sql("""
                                            insert into core.outbox_event (tenant_id, id, aggregate_type, aggregate_id,
                                                   event_type, payload)
                                            values (:t, :id, 'core.master_data_release', :agg, :type,
                                                    jsonb_build_object('releaseNo', :n))""")
                                    .param("t", tenant).param("id", vn.yourhrm.shared.common.id.Ids.newId())
                                    .param("agg", aggregate).param("type", NOTICE_REQUESTED).param("n", releaseNo)
                                    .update();
                            return true;
                        }));
                if (Boolean.TRUE.equals(done)) {
                    queued++;
                }
            } catch (Exception e) {
                log.error("Release {} notice job of tenant {} not queued; the daily catch-up retries", releaseNo,
                        tenant, e);
            }
        }
        return queued;
    }

    /** The outbox aggregate of a release (global data: a name-based id from the release number). */
    static UUID releaseAggregateId(long releaseNo) {
        return UUID.nameUUIDFromBytes(("core.master_data_release:" + releaseNo)
                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    /**
     * Announces {@code releaseNo} to every tenant that has no notice yet, synchronously; returns the number of new
     * notices. Used by the daily catch-up task (the safety net kept by CORE-P2-28).
     */
    public int distribute(long releaseNo) {
        int created = 0;
        for (UUID tenant : tenants.runnableTenants()) {
            try {
                Boolean done = TenantContext.callWith(new TenantContext(tenant, null, "master-data-release", null, null),
                        () -> newTx.execute(s -> notifyTenant(releaseNo)));
                if (Boolean.TRUE.equals(done)) {
                    created++;
                }
            } catch (Exception e) {
                log.error("Release {} notice of tenant {} failed", releaseNo, tenant, e);
            }
        }
        return created;
    }

    /** Releases loaded during the last {@code days} days, announced where missing (daily task). */
    public int catchUp(int days) {
        List<Long> releases = jdbc.sql("""
                select release_no from core.master_data_release where loaded_at > now() - make_interval(days => :d)
                 order by release_no""").param("d", days).query(Long.class).list();
        int n = 0;
        for (long r : releases) {
            n += distribute(r);
        }
        return n;
    }

    /** In the tenant's transaction: the notice (if new), its retired references and the notification. */
    boolean notifyTenant(long releaseNo) {
        UUID tenant = TenantContext.current().tenantId();
        boolean exists = jdbc.sql("select exists (select 1 from core.master_data_release_notice where release_no = :n)")
                .param("n", releaseNo).query(Boolean.class).single();
        if (exists) {
            return false;
        }
        Map<String, Object> release = jdbc.sql("""
                select title, effective_date from core.master_data_release where release_no = :n""")
                .param("n", releaseNo).query().singleRow();
        Map<String, Set<String>> retired = new LinkedHashMap<>();
        jdbc.sql("""
                select dataset, item_code from core.master_data_release_change
                 where release_no = :n and change_type = 'RETIRED'""")
                .param("n", releaseNo)
                .query(rs -> {
                    retired.computeIfAbsent(rs.getString(1), k -> new LinkedHashSet<>()).add(rs.getString(2));
                });
        Map<String, String> replacedBy = new LinkedHashMap<>();
        jdbc.sql("""
                select dataset || ':' || item_code, replaced_by from core.master_data_release_change
                 where release_no = :n and change_type = 'RETIRED' and replaced_by is not null""")
                .param("n", releaseNo).query(rs -> {
                    replacedBy.put(rs.getString(1), rs.getString(2));
                });
        List<Map<String, Object>> refs = new ArrayList<>();
        int count = 0;
        if (!retired.isEmpty()) {
            for (RetiredMasterDataReferences f : finders) {
                for (Reference r : f.find(retired)) {
                    count++;
                    if (refs.size() < MAX_REFERENCES) {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("module", r.module());
                        m.put("entity", r.entity());
                        m.put("recordId", r.recordId() == null ? null : r.recordId().toString());
                        m.put("label", r.label());
                        m.put("dataset", r.dataset());
                        m.put("code", r.code());
                        m.put("replacedBy", replacedBy.get(r.dataset() + ":" + r.code()));
                        refs.add(m);
                    }
                }
            }
        }
        UUID id = jdbc.sql("""
                insert into core.master_data_release_notice (tenant_id, release_no, retired_reference_count,
                       retired_references)
                values (:t, :n, :c, cast(:refs as jsonb))
                on conflict (tenant_id, release_no) do nothing
                returning id""")
                .param("t", tenant).param("n", releaseNo).param("c", count).param("refs", json.write(refs))
                .query(UUID.class).optional().orElse(null);
        if (id == null) {
            return false;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("releaseNo", releaseNo);
        payload.put("title", release.get("title"));
        payload.put("effectiveDate", release.get("effective_date") instanceof java.sql.Date d ? d.toLocalDate()
                : release.get("effective_date"));
        payload.put("retiredReferences", count);
        notifications.send(new Notifications.SendRequest(RecordsNotificationTemplates.MASTER_DATA_RELEASED, "core",
                new Notifications.Recipients(null, List.of(Notifications.Audience.permission(
                        CorePermissions.MASTER_DATA_RELEASE_VIEW, AuthorizationTarget.tenant()))),
                payload, "core.master_data_release_notice", id, "/core/master-data/releases/" + releaseNo,
                "master-data-release:" + releaseNo, null));
        return true;
    }

    @Transactional(readOnly = true)
    public List<ReleaseView> list(int limit) {
        if (limit < 1 || limit > 200) {
            throw ApiException.unprocessable("invalid-limit", "1 <= limit <= 200");
        }
        return jdbc.sql(VIEW + " order by r.release_no desc limit :lim").param("lim", limit)
                .query((rs, n) -> view(rs)).list();
    }

    @Transactional(readOnly = true)
    public ReleaseDetail get(long releaseNo) {
        ReleaseView v = jdbc.sql(VIEW + " where r.release_no = :n").param("n", releaseNo).query((rs, n) -> view(rs))
                .optional().orElseThrow(() -> ApiException.notFound("Master-data release", releaseNo));
        List<Change> changes = jdbc.sql("""
                select dataset, item_code, change_type, label, replaced_by from core.master_data_release_change
                 where release_no = :n order by dataset, change_type desc, item_code""")
                .param("n", releaseNo)
                .query((rs, n) -> new Change(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5)))
                .list();
        String refs = jdbc.sql("select retired_references::text from core.master_data_release_notice where release_no = :n")
                .param("n", releaseNo).query(String.class).optional().orElse("[]");
        return new ReleaseDetail(v, changes, json.listOfMaps(refs));
    }

    @Transactional
    public ReleaseView acknowledge(long releaseNo) {
        int n = jdbc.sql("""
                update core.master_data_release_notice set acknowledged_at = now(), acknowledged_by = :u
                 where release_no = :n and acknowledged_at is null""")
                .param("u", TenantContext.current().userAccountId()).param("n", releaseNo).update();
        if (n == 0) {
            boolean exists = jdbc.sql("select exists (select 1 from core.master_data_release_notice where release_no = :n)")
                    .param("n", releaseNo).query(Boolean.class).single();
            if (!exists) {
                throw ApiException.notFound("Master-data release notice", releaseNo);
            }
        }
        return jdbc.sql(VIEW + " where r.release_no = :n").param("n", releaseNo).query((rs, i) -> view(rs)).single();
    }

    private static final String VIEW = """
            select r.release_no, r.title, r.datasets, r.effective_date, r.published_at,
                   (select coalesce(jsonb_object_agg(change_type, c), '{}'::jsonb)::text
                      from (select change_type, count(*) c from core.master_data_release_change ch
                             where ch.release_no = r.release_no group by change_type) x),
                   n.retired_reference_count, n.notified_at, n.acknowledged_at
              from core.master_data_release r
              left join core.master_data_release_notice n on n.release_no = r.release_no
            """;

    private ReleaseView view(java.sql.ResultSet rs) throws java.sql.SQLException {
        Map<String, Integer> counts = new LinkedHashMap<>();
        json.map(rs.getString(6)).forEach((k, v) -> counts.put(k, ((Number) v).intValue()));
        java.sql.Array ds = rs.getArray(3);
        return new ReleaseView(rs.getLong(1), rs.getString(2), ds == null ? List.of() : List.of((String[]) ds.getArray()),
                rs.getObject(4, LocalDate.class), rs.getObject(5, OffsetDateTime.class).toInstant(), counts,
                (Integer) rs.getObject(7), instant(rs.getObject(8, OffsetDateTime.class)),
                instant(rs.getObject(9, OffsetDateTime.class)));
    }

    private static Instant instant(OffsetDateTime t) {
        return t == null ? null : t.toInstant();
    }
}
