package vn.yourhrm.core.internal.application;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.yourhrm.core.api.CoreEvents.RoleAssignmentChanged;
import vn.yourhrm.core.api.Notifications;
import vn.yourhrm.core.api.Notifications.Recipients;
import vn.yourhrm.core.api.Notifications.SendRequest;
import vn.yourhrm.core.api.Settings;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * The end of time-bound role assignments (BR-CORE-036), run daily per tenant (NFR-CORE-015: idempotent, re-runnable):
 * <ol>
 *   <li>holders of an assignment ending within {@code core.role_grant_expiry_reminder_days} are reminded once;</li>
 *   <li>an assignment whose exclusive end {@code valid_to} has come is processed once: the holder's authorisation cache
 *       is evicted ({@code core.RoleAssignmentChanged(EXPIRED)}) and the holder is notified. The authorisation queries
 *       already ignore it from {@code valid_to} on; the job makes the end visible and immediate.</li>
 * </ol>
 * Assignments that ended long before the feature existed (more than {@link #CATCH_UP_DAYS} days ago) are marked
 * processed without a notification. A revoked assignment is marked processed at revocation.
 */
@Service
public class RoleGrantExpiryJob {

    private static final Logger log = LoggerFactory.getLogger(RoleGrantExpiryJob.class);
    static final int CATCH_UP_DAYS = 7;
    private static final DateTimeFormatter VN_DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    private final JdbcClient jdbc;
    private final Notifications notifications;
    private final Settings settings;
    private final ApplicationEventPublisher events;
    private final BusinessClock clock;

    public RoleGrantExpiryJob(JdbcClient jdbc, Notifications notifications, Settings settings,
            ApplicationEventPublisher events, BusinessClock clock) {
        this.jdbc = jdbc;
        this.notifications = notifications;
        this.settings = settings;
        this.events = events;
        this.clock = clock;
    }

    public record Result(int reminded, int expired) {
    }

    private record Due(UUID id, UUID userId, String roleName, LocalDate validTo) {
    }

    /** One tenant (bound context). */
    @Transactional
    public Result run(LocalDate today) {
        UUID tenant = TenantContext.current().tenantId();
        long days = settings.longValue(AccessConfigCatalogues.SETTING_REMINDER_DAYS, Settings.Scope.tenant(), today);
        int reminded = 0;
        if (days > 0) {
            List<Due> soon = due("""
                     and ra.valid_to > :d and ra.valid_to <= :d + cast(:days as int) and ra.expiry_reminded_at is null
                     and ra.valid_from < ra.valid_to""", tenant, today, days);
            for (Due d : soon) {
                notify(AccessConfigCatalogues.EVENT_GRANT_EXPIRING, d);
                jdbc.sql("update core.role_assignment set expiry_reminded_at = now() where tenant_id = :t and id = :id")
                        .param("t", tenant).param("id", d.id()).update();
                reminded++;
            }
        }
        // old ends: processed silently
        jdbc.sql("""
                        update core.role_assignment set expiry_processed_at = now()
                         where tenant_id = :t and valid_to is not null and expiry_processed_at is null
                           and valid_to < :d - cast(:catch as int)""")
                .param("t", tenant).param("d", today).param("catch", CATCH_UP_DAYS).update();
        List<Due> ended = due(" and ra.valid_to <= :d and ra.expiry_processed_at is null", tenant, today, 0);
        for (Due d : ended) {
            jdbc.sql("update core.role_assignment set expiry_processed_at = now() where tenant_id = :t and id = :id")
                    .param("t", tenant).param("id", d.id()).update();
            events.publishEvent(new RoleAssignmentChanged(tenant, d.userId(), d.id(), "EXPIRED"));
            notify(AccessConfigCatalogues.EVENT_GRANT_EXPIRED, d);
        }
        if (reminded > 0 || !ended.isEmpty()) {
            log.info("Role grant expiry of tenant {} on {}: {} reminded, {} expired", tenant, today, reminded,
                    ended.size());
        }
        return new Result(reminded, ended.size());
    }

    private List<Due> due(String where, UUID tenant, LocalDate today, long days) {
        return jdbc.sql("""
                        select ra.id, ra.user_id, r.name_vi, ra.valid_to
                          from core.role_assignment ra
                          join core.role r on r.tenant_id = ra.tenant_id and r.id = ra.role_id
                         where ra.tenant_id = :t and ra.valid_to is not null""" + " " + where + " order by ra.valid_to, ra.id")
                .param("t", tenant).param("d", today).param("days", (int) days)
                .query((rs, n) -> new Due(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                        rs.getDate(4).toLocalDate()))
                .list();
    }

    private void notify(String event, Due d) {
        try {
            notifications.send(new SendRequest(event, "core", Recipients.users(d.userId()),
                    Map.of("roleName", d.roleName(), "validTo", VN_DATE.format(d.validTo())), "core.role_assignment",
                    d.id(), "/core/me", event + ":" + d.id(), null));
        } catch (RuntimeException e) {
            log.warn("Notification {} of assignment {} not sent: {}", event, d.id(), e.toString());
        }
    }
}
