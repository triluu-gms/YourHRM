package vn.yourhrm.attendance.api;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * {@code att.DeviceClockDriftDetected} (BR-ATT-026): the clock of an online device differs from the server clock by
 * more than the legal entity's threshold ({@code att.device_clock_drift_minutes}). Raised at most once a day per
 * device. No personal data.
 *
 * @param offsetSeconds   device clock minus server clock
 * @param thresholdMinutes the threshold in force
 * @param corrected        the device's punches are normalised by the offset ({@code apply_clock_correction})
 */
public record DeviceClockDriftDetected(UUID tenantId, UUID legalEntityId, UUID deviceId, String deviceCode,
        int offsetSeconds, long thresholdMinutes, boolean corrected, Instant measuredAt) implements AttendanceEvent {

    public static final String TYPE = "att.DeviceClockDriftDetected";

    @Override
    public String eventType() {
        return TYPE;
    }

    @Override
    public String aggregateType() {
        return "device";
    }

    @Override
    public UUID aggregateId() {
        return deviceId;
    }

    @Override
    public LocalDate effectiveDate() {
        return measuredAt.atZone(java.time.ZoneId.of("Asia/Ho_Chi_Minh")).toLocalDate();
    }
}
