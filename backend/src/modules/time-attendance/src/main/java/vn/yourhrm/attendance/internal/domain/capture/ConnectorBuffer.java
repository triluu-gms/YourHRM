package vn.yourhrm.attendance.internal.domain.capture;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Optional;
import vn.yourhrm.attendance.internal.domain.capture.DevicePayloads.DevicePunch;

/**
 * The store-and-forward contract of an on-premise connector agent (NFR-ATT-004), as a reference implementation (used
 * by the fake adapter in tests and as the specification for the agent build): punches read from the terminal are kept
 * in order while the server is unreachable, for at least {@link #MIN_RETENTION} (7 days); they leave the buffer only
 * when the server has acknowledged the batch that carried them. A batch keeps its id when it is re-sent (the server's
 * receipt table makes the re-send a no-op), so a lost acknowledgement never doubles punches.
 *
 * <p>Not thread-safe; the agent drives it from one loop.
 */
public final class ConnectorBuffer {

    /** NFR-ATT-004: at least seven days of punches survive an outage. */
    public static final Duration MIN_RETENTION = Duration.ofDays(7);

    private record Entry(DevicePunch punch, Instant readAt) {
    }

    /** A batch ready to send: its id is stable until {@link #acknowledge} removes it. */
    public record Batch(String batchId, List<DevicePunch> punches) {
    }

    private final Deque<Entry> entries = new ArrayDeque<>();
    private final Duration retention;
    private final int capacity;
    private Batch inFlight;
    private long dropped;

    /**
     * @param retention how long an unsent punch is kept (at least {@link #MIN_RETENTION})
     * @param capacity  maximum punches kept (a 10,000-employee site punches ~40,000 times in 7 days)
     */
    public ConnectorBuffer(Duration retention, int capacity) {
        if (retention.compareTo(MIN_RETENTION) < 0) {
            throw new IllegalArgumentException("The buffer must keep punches for at least " + MIN_RETENTION);
        }
        if (capacity < 1) {
            throw new IllegalArgumentException("capacity");
        }
        this.retention = retention;
        this.capacity = capacity;
    }

    /** Keeps a punch read from the terminal at {@code now}. The oldest punch is dropped only when the buffer is full. */
    public void add(DevicePunch punch, Instant now) {
        if (entries.size() >= capacity) {
            entries.removeFirst();
            dropped++;
        }
        entries.addLast(new Entry(punch, now));
    }

    /** Drops punches older than the retention (counted in {@link #dropped()}). */
    public void expire(Instant now) {
        while (!entries.isEmpty() && entries.peekFirst().readAt().isBefore(now.minus(retention))
                && (inFlight == null || !inFlight.punches().contains(entries.peekFirst().punch()))) {
            entries.removeFirst();
            dropped++;
        }
    }

    /**
     * The batch to send: the one in flight again (same id) when it was not acknowledged, else the next
     * {@code maxSize} punches under a new id derived from their content.
     */
    public Optional<Batch> next(int maxSize) {
        if (inFlight != null) {
            return Optional.of(inFlight);
        }
        if (entries.isEmpty()) {
            return Optional.empty();
        }
        List<DevicePunch> items = new ArrayList<>();
        for (Entry e : entries) {
            if (items.size() == maxSize) {
                break;
            }
            items.add(e.punch());
        }
        StringBuilder key = new StringBuilder();
        items.forEach(p -> key.append(p.enrolId()).append('|').append(p.localTime()).append('|')
                .append(p.direction()).append('\n'));
        inFlight = new Batch(DevicePayloads.payloadKey("agent", key.toString().getBytes(StandardCharsets.UTF_8)),
                List.copyOf(items));
        return Optional.of(inFlight);
    }

    /** The server stored (or had already stored) the batch: its punches leave the buffer. */
    public void acknowledge(String batchId) {
        if (inFlight == null || !inFlight.batchId().equals(batchId)) {
            return;
        }
        for (int i = 0; i < inFlight.punches().size(); i++) {
            entries.removeFirst();
        }
        inFlight = null;
    }

    public int size() {
        return entries.size();
    }

    /** Read time of the oldest unsent punch (reported in the heartbeat). */
    public Optional<Instant> oldest() {
        return Optional.ofNullable(entries.peekFirst()).map(Entry::readAt);
    }

    public long dropped() {
        return dropped;
    }
}
