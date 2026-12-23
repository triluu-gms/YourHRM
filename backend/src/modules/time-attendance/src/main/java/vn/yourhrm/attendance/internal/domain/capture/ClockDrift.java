package vn.yourhrm.attendance.internal.domain.capture;

import java.time.Duration;
import java.time.Instant;

/**
 * Clock drift of a device (BR-ATT-026, NFR-ATT-004): the device reports its own clock with every batch / heartbeat;
 * offset = device clock (read in the device's zone) − server receive time. A network delay makes the measured offset a
 * few seconds negative, so only drifts above the threshold (minutes) are alerts. With correction on, a punch's UTC time
 * is moved by −offset; its {@code local_ts} stays as the device wrote it (evidence) and the dedup key keeps using the
 * uncorrected time, so re-sends with another offset estimate stay duplicates.
 */
public final class ClockDrift {

    private ClockDrift() {
    }

    /** Offset in whole seconds (device − server). */
    public static int offsetSeconds(Instant deviceNow, Instant serverNow) {
        long s = Duration.between(serverNow, deviceNow).getSeconds();
        return Math.clamp(s, Integer.MIN_VALUE, Integer.MAX_VALUE);
    }

    /** True when |offset| is above {@code thresholdMinutes} (threshold 0 or less = never). */
    public static boolean drifted(int offsetSeconds, long thresholdMinutes) {
        return thresholdMinutes > 0 && Math.abs((long) offsetSeconds) > thresholdMinutes * 60;
    }

    /** The punch time corrected by the device's offset. */
    public static Instant corrected(Instant punchAt, int offsetSeconds) {
        return punchAt.minusSeconds(offsetSeconds);
    }
}
