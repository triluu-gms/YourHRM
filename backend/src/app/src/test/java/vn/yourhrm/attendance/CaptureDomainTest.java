package vn.yourhrm.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import vn.yourhrm.attendance.internal.domain.capture.CheckInRules;
import vn.yourhrm.attendance.internal.domain.capture.CheckInRules.Action;
import vn.yourhrm.attendance.internal.domain.capture.CheckInRules.Evaluation;
import vn.yourhrm.attendance.internal.domain.capture.CheckInRules.Outcome;
import vn.yourhrm.attendance.internal.domain.capture.CheckInRules.Policy;
import vn.yourhrm.attendance.internal.domain.capture.CheckInRules.Previous;
import vn.yourhrm.attendance.internal.domain.capture.CheckInRules.Signals;
import vn.yourhrm.attendance.internal.domain.capture.CheckInRules.Zone;
import vn.yourhrm.attendance.internal.domain.capture.CheckInRules.ZoneMode;
import vn.yourhrm.attendance.internal.domain.capture.ClockDrift;
import vn.yourhrm.attendance.internal.domain.capture.ConnectorBuffer;
import vn.yourhrm.attendance.internal.domain.capture.DevicePayloads;
import vn.yourhrm.attendance.internal.domain.capture.DevicePayloads.DevicePunch;
import vn.yourhrm.attendance.internal.domain.capture.DevicePayloads.Parsed;
import vn.yourhrm.attendance.internal.domain.capture.GeoMath;
import vn.yourhrm.attendance.internal.domain.capture.IpRanges;
import vn.yourhrm.attendance.internal.domain.capture.PunchMerge;
import vn.yourhrm.attendance.internal.domain.capture.PunchMerge.Kept;

/** Pure rules of online time capture (Dev2 ta-p2: BR-ATT-021/023/024/026, NFR-ATT-004/009). */
class CaptureDomainTest {

    // ------------------------------------------------------------------------------------- adapters (021)

    @Test
    void theZktecoAdmsAdapterReadsAttlogLinesAndRefusesBiometricData() {
        Parsed p = DevicePayloads.parseText(DevicePayloads.ZKTECO_ADMS, String.join("\n",
                "101\t2027-01-05 07:58:03\t0\t1\t0\t0",
                "101\t2027-01-05 17:02:00\t1\t15",
                "202\t2027-01-05 08:00:00\t3\t4",
                "FP PIN=101\tFID=1\tTMP=AAAA",
                "bad line",
                "303\t2027-13-05 08:00:00\t0\t1",
                ""));
        assertThat(p.punches()).containsExactly(
                new DevicePunch("101", LocalDateTime.of(2027, 1, 5, 7, 58, 3), "IN", "FINGERPRINT"),
                new DevicePunch("101", LocalDateTime.of(2027, 1, 5, 17, 2), "OUT", "FACE"),
                new DevicePunch("202", LocalDateTime.of(2027, 1, 5, 8, 0), "UNKNOWN", "CARD"));
        assertThat(p.errors()).extracting(DevicePayloads.LineError::code)
                .containsExactly("biometric-data-refused", "invalid-line", "invalid-time");
    }

    @Test
    void theFakeAdapterAndPayloadKeysAreStable() {
        Parsed p = DevicePayloads.parseText(DevicePayloads.FAKE, "7,2027-01-05T08:00:00,in\n8,2027-01-05T08:01:00");
        assertThat(p.punches()).extracting(DevicePunch::direction).containsExactly("IN", "UNKNOWN");
        byte[] body = "x".getBytes();
        assertThat(DevicePayloads.payloadKey("D1", body)).isEqualTo(DevicePayloads.payloadKey("D1", body))
                .isNotEqualTo(DevicePayloads.payloadKey("D2", body)).startsWith("sha256:").hasSize(63);
    }

    // ---------------------------------------------------------------------------------- clock / merge (026)

    @Test
    void clockDriftIsMeasuredAgainstTheServerAndCorrectsTheUtcTime() {
        Instant server = Instant.parse("2027-01-05T01:00:00Z");
        int off = ClockDrift.offsetSeconds(server.plusSeconds(420), server);
        assertThat(off).isEqualTo(420);
        assertThat(ClockDrift.drifted(off, 5)).isTrue();
        assertThat(ClockDrift.drifted(-299, 5)).isFalse();
        assertThat(ClockDrift.drifted(10_000, 0)).isFalse();
        assertThat(ClockDrift.corrected(server, 420)).isEqualTo(server.minusSeconds(420));
    }

    @Test
    void aPunchWithinTheWindowMergesIntoTheNearestKeptPunch() {
        Instant t = Instant.parse("2027-01-05T01:00:00Z");
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        List<Kept> kept = List.of(new Kept(a, t), new Kept(b, t.plusSeconds(50)));
        assertThat(PunchMerge.into(kept, t.plusSeconds(40), Duration.ofSeconds(60))).map(Kept::id).contains(b);
        assertThat(PunchMerge.into(kept, t.minusSeconds(60), Duration.ofSeconds(60))).map(Kept::id).contains(a);
        assertThat(PunchMerge.into(kept, t.minusSeconds(61), Duration.ofSeconds(60))).isEmpty();
        assertThat(PunchMerge.into(kept, t, Duration.ZERO)).isEmpty();
    }

    // ------------------------------------------------------------------------------- offline buffer (NFR-004)

    @Test
    void theAgentBufferKeepsSevenDaysAndReSendsAnUnacknowledgedBatchUnderTheSameId() {
        assertThatThrownBy(() -> new ConnectorBuffer(Duration.ofDays(6), 10))
                .isInstanceOf(IllegalArgumentException.class);
        ConnectorBuffer buf = new ConnectorBuffer(Duration.ofDays(7), 1000);
        Instant start = Instant.parse("2027-01-01T00:00:00Z");
        for (int d = 0; d < 8; d++) {
            buf.add(new DevicePunch("1", LocalDateTime.of(2027, 1, 1 + d, 8, 0), "IN", null), start.plus(Duration
                    .ofDays(d)));
        }
        Instant now = start.plus(Duration.ofDays(7)).plusSeconds(1);
        buf.expire(now);
        assertThat(buf.size()).isEqualTo(7); // the 8-day-old punch is beyond the retention
        assertThat(buf.dropped()).isEqualTo(1);
        var first = buf.next(5).orElseThrow();
        assertThat(buf.next(5).orElseThrow().batchId()).isEqualTo(first.batchId()); // lost ack: same batch again
        buf.acknowledge(first.batchId());
        assertThat(buf.size()).isEqualTo(2);
        var second = buf.next(5).orElseThrow();
        assertThat(second.batchId()).isNotEqualTo(first.batchId());
        assertThat(second.punches()).hasSize(2);
        buf.acknowledge(second.batchId());
        assertThat(buf.next(5)).isEmpty();
    }

    // ------------------------------------------------------------------------------------ check-in (023/024)

    static final Instant NOW = Instant.parse("2027-01-05T01:00:00Z");
    static final Zone OFFICE = new Zone(UUID.randomUUID(), 10.7769, 106.7009, 150, Set.of("CORP"),
            Set.of("aa:bb:cc:dd:ee:ff"));

    static Policy policy(ZoneMode mode) {
        return new Policy(mode, Action.REVIEW, Action.REVIEW, false, false, 100, List.of(), 72);
    }

    static Signals mobile(Double lat, Double lng, Double acc, String ssid, String bssid, Boolean mock) {
        return new Signals(CheckInRules.MOBILE, lat, lng, acc, ssid, bssid, mock, false, false, null, null, NOW,
                null);
    }

    @Test
    void geofenceOrWifiAcceptsInsideAndHoldsOutsideForReview() {
        Evaluation in = CheckInRules.evaluate(policy(ZoneMode.GEOFENCE_OR_WIFI),
                mobile(10.7770, 106.7010, 15d, null, null, false), List.of(OFFICE), null);
        assertThat(in.outcome()).isEqualTo(Outcome.ACCEPTED);
        assertThat(in.distanceM()).isLessThan(20);
        Evaluation far = CheckInRules.evaluate(policy(ZoneMode.GEOFENCE_OR_WIFI),
                mobile(10.80, 106.70, 15d, null, null, false), List.of(OFFICE), null);
        assertThat(far.outcome()).isEqualTo(Outcome.REVIEW);
        assertThat(far.reasons()).containsExactly(CheckInRules.OUTSIDE_ZONE);
        // outside the circle but on the office access point
        Evaluation wifi = CheckInRules.evaluate(policy(ZoneMode.GEOFENCE_OR_WIFI),
                mobile(10.80, 106.70, 15d, "CORP", "AA-BB-CC-DD-EE-FF", false), List.of(OFFICE), null);
        assertThat(wifi.outcome()).isEqualTo(Outcome.ACCEPTED);
        assertThat(wifi.wifiMatched()).isTrue();
        // an SSID alone is not enough where the zone lists BSSIDs
        Evaluation ssidOnly = CheckInRules.evaluate(policy(ZoneMode.WIFI),
                mobile(null, null, null, "CORP", "11:22:33:44:55:66", false), List.of(OFFICE), null);
        assertThat(ssidOnly.reasons()).containsExactly(CheckInRules.WIFI_NOT_ALLOWED);
        Policy reject = new Policy(ZoneMode.GEOFENCE, Action.REJECT, Action.REVIEW, false, false, 100, List.of(), 72);
        assertThat(CheckInRules.evaluate(reject, mobile(10.80, 106.70, 15d, null, null, false), List.of(OFFICE), null)
                .outcome()).isEqualTo(Outcome.REJECTED);
        assertThat(CheckInRules.evaluate(policy(ZoneMode.GEOFENCE), mobile(10.7770, 106.7010, 15d, null, null, false),
                List.of(), null).reasons()).containsExactly(CheckInRules.NO_ZONE);
        assertThat(CheckInRules.evaluate(policy(ZoneMode.GEOFENCE), mobile(10.7770, 106.7010, 500d, null, null, false),
                List.of(OFFICE), null).reasons()).containsExactly(CheckInRules.LOW_ACCURACY);
    }

    @Test
    void spoofedLocationsAreFlagged() {
        Evaluation mock = CheckInRules.evaluate(policy(ZoneMode.GEOFENCE),
                mobile(10.7770, 106.7010, 15d, null, null, true), List.of(OFFICE), null);
        assertThat(mock.outcome()).isEqualTo(Outcome.REVIEW);
        assertThat(mock.mockLocation()).isTrue();
        assertThat(mock.integrityFlags()).contains("MOCK_PROVIDER");
        // Hà Nội ten minutes before a check-in in Hồ Chí Minh City
        Evaluation travel = CheckInRules.evaluate(policy(ZoneMode.GEOFENCE),
                mobile(10.7770, 106.7010, 15d, null, null, false), List.of(OFFICE),
                new Previous(NOW.minusSeconds(600), 21.0285, 105.8542));
        assertThat(travel.reasons()).containsExactly(CheckInRules.IMPOSSIBLE_TRAVEL);
        assertThat(CheckInRules.evaluate(policy(ZoneMode.GEOFENCE), mobile(10.7770, 106.7010, 0d, null, null, false),
                List.of(OFFICE), null).reasons()).containsExactly(CheckInRules.SUSPICIOUS_ACCURACY);
    }

    @Test
    void aRequiredSelfieWithoutConsentIsHeldForReviewNotRefused() {
        // Dev2 ta-p2-r2, D-ta-dev2-04
        Policy selfie = new Policy(ZoneMode.NONE, Action.REVIEW, Action.REVIEW, true, false, 100, List.of(), 72);
        Signals noPhoto = mobile(null, null, null, null, null, null);
        Signals photo = new Signals(CheckInRules.MOBILE, null, null, null, null, null, null, null, true, true, null,
                NOW, null);
        for (Signals s : List.of(noPhoto, photo)) {
            Evaluation ev = CheckInRules.evaluate(selfie, s, List.of(), null, false);
            assertThat(ev.outcome()).isEqualTo(Outcome.REVIEW);
            assertThat(ev.reasons()).containsExactly(CheckInRules.SELFIE_NO_CONSENT);
        }
        // with consent the phase-2 rules stand: no photo → REJECTED, photo → ACCEPTED
        assertThat(CheckInRules.evaluate(selfie, noPhoto, List.of(), null, true).outcome())
                .isEqualTo(Outcome.REJECTED);
        assertThat(CheckInRules.evaluate(selfie, photo, List.of(), null, true).outcome())
                .isEqualTo(Outcome.ACCEPTED);
        // selfie not required: consent does not matter
        Policy optional = new Policy(ZoneMode.NONE, Action.REVIEW, Action.REVIEW, false, false, 100, List.of(), 72);
        assertThat(CheckInRules.evaluate(optional, noPhoto, List.of(), null, false).outcome())
                .isEqualTo(Outcome.ACCEPTED);
    }

    @Test
    void selfieLivenessOfflineAndWebIpRules() {
        Policy selfie = new Policy(ZoneMode.NONE, Action.REVIEW, Action.REVIEW, true, true, 100, List.of(), 72);
        assertThat(CheckInRules.evaluate(selfie, mobile(null, null, null, null, null, null), List.of(), null)
                .outcome()).isEqualTo(Outcome.REJECTED);
        Signals withSelfie = new Signals(CheckInRules.MOBILE, null, null, null, null, null, null, null, true, false,
                null, NOW, null);
        assertThat(CheckInRules.evaluate(selfie, withSelfie, List.of(), null).reasons())
                .containsExactly(CheckInRules.LIVENESS_FAILED);
        Signals old = new Signals(CheckInRules.MOBILE, null, null, null, null, null, null, null, false, null, null,
                NOW, NOW.minus(Duration.ofHours(80)));
        assertThat(CheckInRules.evaluate(policy(ZoneMode.NONE), old, List.of(), null).reasons())
                .containsExactly(CheckInRules.OFFLINE_TOO_OLD);
        Policy web = new Policy(ZoneMode.GEOFENCE, Action.REVIEW, Action.REVIEW, true, false, 100,
                List.of("203.0.113.0/24"), 72);
        Signals ok = new Signals(CheckInRules.WEB, null, null, null, null, null, null, null, false, null,
                "203.0.113.9", NOW, null);
        assertThat(CheckInRules.evaluate(web, ok, List.of(), null).outcome()).isEqualTo(Outcome.ACCEPTED);
        Signals bad = new Signals(CheckInRules.WEB, null, null, null, null, null, null, null, false, null,
                "198.51.100.1", NOW, null);
        assertThat(CheckInRules.evaluate(web, bad, List.of(), null).reasons())
                .containsExactly(CheckInRules.IP_NOT_ALLOWED);
    }

    @Test
    void ipRangesAndDistances() {
        assertThat(IpRanges.allowed("10.1.2.3", List.of("10.0.0.0/8"))).isTrue();
        assertThat(IpRanges.allowed("11.1.2.3", List.of("10.0.0.0/8", "11.1.2.4"))).isFalse();
        assertThat(IpRanges.allowed("2001:db8::1", List.of("2001:db8::/32"))).isTrue();
        assertThat(IpRanges.allowed("example.com", List.of("0.0.0.0/0"))).isFalse();
        assertThat(IpRanges.allowed("1.2.3.4", List.of())).isTrue();
        assertThat(IpRanges.valid("10.0.0.0/33")).isFalse();
        assertThat(IpRanges.valid("10.0.0.0/8")).isTrue();
        // HCMC Opera House → Ben Thanh market, about 750 m
        assertThat(GeoMath.distanceMeters(10.7769, 106.7032, 10.7725, 106.6980)).isBetween(700d, 800d);
    }
}
