package vn.yourhrm.attendance.internal.application.roster;

import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import vn.yourhrm.attendance.api.PlannedDaysChanged;
import vn.yourhrm.core.api.Notifications;
import vn.yourhrm.core.api.Notifications.Audience;
import vn.yourhrm.core.api.Notifications.Recipients;
import vn.yourhrm.core.api.Notifications.SendRequest;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Tells the employee about their published shifts (BR-ATT-017 "thông báo khi công bố và khi thay đổi"): a publication
 * ({@link RosterNotifications#ROSTER_PUBLISHED}), a changed line, a cancelled roster or an approved shift swap
 * ({@link RosterNotifications#ROSTER_CHANGED}). Only changes reaching today or later are announced. After commit; a
 * failure is logged and never undoes the change.
 */
@Component
class RosterNotifier {

    private static final Logger log = LoggerFactory.getLogger(RosterNotifier.class);
    private static final DateTimeFormatter VN_DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    private final Notifications notifications;
    private final BusinessClock clock;

    RosterNotifier(Notifications notifications, BusinessClock clock) {
        this.notifications = notifications;
        this.clock = clock;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void onPlannedDays(PlannedDaysChanged e) {
        if (e.rangeTo().isBefore(clock.today())) {
            return;
        }
        String template = "ROSTER_PUBLISHED".equals(e.cause()) ? RosterNotifications.ROSTER_PUBLISHED
                : RosterNotifications.ROSTER_CHANGED;
        String refType = "SHIFT_SWAP".equals(e.cause()) ? "att.shift_swap_request" : "att.roster";
        String link = "/attendance/me/schedule?from=" + e.rangeFrom() + "&to=" + e.rangeTo();
        Runnable send = () -> notifications.send(new SendRequest(template, "att",
                new Recipients(null, List.of(Audience.employee(e.employmentId()))),
                Map.of("fromDate", VN_DATE.format(e.rangeFrom()), "toDate", VN_DATE.format(e.rangeTo())), refType,
                e.sourceId(), link, "att-roster:" + e.employmentId() + ":" + e.cause() + ":" + e.sourceId() + ":"
                        + e.rangeFrom() + ":" + e.rangeTo() + ":" + System.currentTimeMillis() / 60_000, null));
        UUID tenant = e.tenantId();
        try {
            if (TenantContext.isBound() && TenantContext.current().tenantId().equals(tenant)) {
                send.run();
            } else {
                TenantContext.runWith(new TenantContext(tenant, null, "att-notify", null, null), send);
            }
        } catch (RuntimeException ex) {
            log.warn("Roster change of employment {} not notified: {}", e.employmentId(), ex.getMessage());
        }
    }
    /** The colleague is asked to swap, or the requester learns that the colleague declined (BR-ATT-019). */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void onSwapNotice(ShiftSwapService.SwapNotice n) {
        Runnable send = () -> notifications.send(new SendRequest(n.template(), "att",
                new Recipients(null, List.of(Audience.employee(n.employmentId()))),
                Map.of("workDate", VN_DATE.format(n.workDate())), "att.shift_swap_request", n.swapId(),
                "/attendance/me/shift-swaps", "att-swap:" + n.template() + ":" + n.swapId(), null));
        try {
            if (TenantContext.isBound() && TenantContext.current().tenantId().equals(n.tenantId())) {
                send.run();
            } else {
                TenantContext.runWith(new TenantContext(n.tenantId(), null, "att-notify", null, null), send);
            }
        } catch (RuntimeException ex) {
            log.warn("Shift swap {} not notified: {}", n.swapId(), ex.getMessage());
        }
    }
}
