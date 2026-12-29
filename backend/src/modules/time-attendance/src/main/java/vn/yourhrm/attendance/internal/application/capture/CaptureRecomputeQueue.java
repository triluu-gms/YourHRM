package vn.yourhrm.attendance.internal.application.capture;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import vn.yourhrm.attendance.internal.application.punch.PunchesMatched;

/**
 * Deferred recalculation of the days that received online punches (NFR-ATT-001/002): a connector may push hundreds of
 * punches a second at a shift change, so a batch does not recompute its days in the request; the days are collected
 * here (per tenant and employment, widest range) and {@link #drain()} hands them to daily processing as
 * {@link PunchesMatched} — every 30 s by {@code CaptureScheduling}, within the 5-minute latency of NFR-ATT-002. A lost
 * queue (restart) is caught up by the nightly recalculation of the open periods.
 */
@Component
public class CaptureRecomputeQueue {

    private final Map<UUID, Map<UUID, LocalDate[]>> pending = new ConcurrentHashMap<>();
    private final ApplicationEventPublisher events;

    public CaptureRecomputeQueue(ApplicationEventPublisher events) {
        this.events = events;
    }

    /** Adds the ranges of a committed batch. */
    public void add(UUID tenantId, Map<UUID, LocalDate[]> ranges) {
        Map<UUID, LocalDate[]> t = pending.computeIfAbsent(tenantId, k -> new ConcurrentHashMap<>());
        ranges.forEach((emp, r) -> t.merge(emp, r.clone(), (a, b) -> new LocalDate[] {
                a[0].isBefore(b[0]) ? a[0] : b[0], a[1].isAfter(b[1]) ? a[1] : b[1]}));
    }

    /** Recomputes every pending day now; the number of employments handed over. */
    public int drain() {
        int n = 0;
        for (UUID tenant : pending.keySet()) {
            Map<UUID, LocalDate[]> t = pending.remove(tenant);
            if (t == null || t.isEmpty()) {
                continue;
            }
            n += t.size();
            events.publishEvent(new PunchesMatched(tenant, new HashMap<>(t)));
        }
        return n;
    }

    public int size() {
        return pending.values().stream().mapToInt(Map::size).sum();
    }
}
