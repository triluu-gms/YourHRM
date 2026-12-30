package vn.yourhrm.core.internal.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import org.junit.jupiter.api.Test;

/** BR-CORE-073 timing rules (quiet hours, digest time) in Vietnam time. */
class DeliveryTimingTest {

    static Instant vn(String localDateTime) {
        return LocalDateTime.parse(localDateTime).atZone(DeliveryTiming.VN).toInstant();
    }

    @Test
    void digestIsTodayWhenStillAheadElseTomorrow() {
        assertThat(DeliveryTiming.nextDigest(vn("2026-12-22T07:30"), LocalTime.of(8, 0)))
                .isEqualTo(vn("2026-12-22T08:00"));
        assertThat(DeliveryTiming.nextDigest(vn("2026-12-22T08:00"), LocalTime.of(8, 0)))
                .isEqualTo(vn("2026-12-23T08:00"));
        assertThat(DeliveryTiming.nextDigest(vn("2026-12-22T21:00"), null)).isEqualTo(vn("2026-12-23T08:00"));
    }

    @Test
    void quietHoursAcrossMidnight() {
        LocalTime from = LocalTime.of(22, 0);
        LocalTime to = LocalTime.of(7, 0);
        assertThat(DeliveryTiming.endOfQuietHours(vn("2026-12-22T23:15"), from, to)).isEqualTo(vn("2026-12-23T07:00"));
        assertThat(DeliveryTiming.endOfQuietHours(vn("2026-12-23T02:00"), from, to)).isEqualTo(vn("2026-12-23T07:00"));
        assertThat(DeliveryTiming.endOfQuietHours(vn("2026-12-23T07:00"), from, to)).isNull();
        assertThat(DeliveryTiming.endOfQuietHours(vn("2026-12-22T21:59"), from, to)).isNull();
    }

    @Test
    void quietHoursWithinADayAndNone() {
        assertThat(DeliveryTiming.endOfQuietHours(vn("2026-12-22T12:30"), LocalTime.NOON, LocalTime.of(13, 30)))
                .isEqualTo(vn("2026-12-22T13:30"));
        assertThat(DeliveryTiming.endOfQuietHours(vn("2026-12-22T14:00"), LocalTime.NOON, LocalTime.of(13, 30)))
                .isNull();
        assertThat(DeliveryTiming.endOfQuietHours(vn("2026-12-22T14:00"), null, null)).isNull();
    }
}
