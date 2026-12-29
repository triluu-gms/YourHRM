package vn.yourhrm.attendance.internal.domain.capture;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * Decision of a mobile / web check-in (BR-ATT-023 / 024, NFR-ATT-009). Pure: the service gathers the policy (Core
 * settings of the legal entity), the zones of the employee's legal entity / location and the client's signals, and
 * stores what this returns. Nothing here keeps or logs coordinates.
 *
 * <p>Outcome: a reason of {@link Action#REJECT} level → REJECTED (no punch is stored); else any reason → REVIEW (the
 * punch is stored but not used until a reviewer accepts it); else ACCEPTED.
 */
public final class CheckInRules {

    private CheckInRules() {
    }

    public static final String MOBILE = "MOBILE";
    public static final String WEB = "WEB";

    public enum ZoneMode {
        /** No location check. */
        NONE,
        GEOFENCE,
        WIFI,
        GEOFENCE_OR_WIFI,
        GEOFENCE_AND_WIFI
    }

    public enum Action {
        REVIEW, REJECT
    }

    public enum Outcome {
        ACCEPTED, REVIEW, REJECTED
    }

    // reason codes (stored in att.punch_capture.reasons, shown translated)
    public static final String OUTSIDE_ZONE = "OUTSIDE_ZONE";
    public static final String NO_ZONE = "NO_ZONE_CONFIGURED";
    public static final String NO_LOCATION = "NO_LOCATION";
    public static final String LOW_ACCURACY = "LOW_ACCURACY";
    public static final String WIFI_NOT_ALLOWED = "WIFI_NOT_ALLOWED";
    public static final String MOCK_LOCATION = "MOCK_LOCATION";
    public static final String ROOTED_DEVICE = "ROOTED_DEVICE";
    public static final String IMPOSSIBLE_TRAVEL = "IMPOSSIBLE_TRAVEL";
    public static final String SUSPICIOUS_ACCURACY = "SUSPICIOUS_ACCURACY";
    public static final String SELFIE_MISSING = "SELFIE_MISSING";
    public static final String LIVENESS_FAILED = "LIVENESS_FAILED";
    public static final String IP_NOT_ALLOWED = "IP_NOT_ALLOWED";
    public static final String OFFLINE_TOO_OLD = "OFFLINE_TOO_OLD";
    public static final String CLIENT_CLOCK_AHEAD = "CLIENT_CLOCK_AHEAD";
    // Dev2 ta-p2-r2 (D-ta-dev2-04): the policy requires a selfie but the employee has not consented to keeping it
    public static final String SELFIE_NO_CONSENT = "SELFIE_NO_CONSENT";
    // end Dev2 ta-p2-r2

    /** Above this speed between two check-ins the second one is treated as a spoofed position (NFR-ATT-009). */
    public static final double MAX_TRAVEL_KMH = 250;

    /** The legal entity's check-in policy (Core settings). */
    public record Policy(ZoneMode zoneMode, Action outsideAction, Action spoofAction, boolean selfieRequired,
            boolean livenessRequired, int maxAccuracyM, List<String> ipRanges, int offlineMaxHours) {
    }

    /** An allowed zone: centre + radius (both may be null for a Wi-Fi only zone) and its networks. */
    public record Zone(UUID id, Double latitude, Double longitude, Integer radiusM, Set<String> ssids,
            Set<String> bssids) {

        boolean hasCircle() {
            return latitude != null && longitude != null && radiusM != null;
        }

        boolean hasNetworks() {
            return !ssids.isEmpty() || !bssids.isEmpty();
        }
    }

    /** The previous check-in of the employee with a position (impossible travel). */
    public record Previous(Instant at, double latitude, double longitude) {
    }

    /** What the client sent; null = not sent. */
    public record Signals(String channel, Double latitude, Double longitude, Double accuracyM, String ssid,
            String bssid, Boolean mockLocation, Boolean rooted, boolean selfie, Boolean livenessPassed, String ip,
            Instant serverAt, Instant clientCapturedAt) {
    }

    public record Evaluation(Outcome outcome, List<String> reasons, UUID zoneId, Integer distanceM,
            Boolean wifiMatched, Boolean ipAllowed, boolean mockLocation, List<String> integrityFlags) {
    }

    /** As {@link #evaluate(Policy, Signals, List, Previous, boolean)} for an employee who consented to the selfie. */
    public static Evaluation evaluate(Policy p, Signals s, List<Zone> zones, Previous previous) {
        return evaluate(p, s, zones, previous, true);
    }

    /**
     * @param selfieConsent the employee consented to keeping a check-in selfie (NFR-ATT-008). D-ta-dev2-04: when the
     *                      policy requires a selfie and there is no consent, the check-in is held for REVIEW
     *                      ({@link #SELFIE_NO_CONSENT}) whether or not a photo was sent (the photo is never kept), so a
     *                      manager decides instead of the selfie rule being silently skipped or the punch refused.
     */
    public static Evaluation evaluate(Policy p, Signals s, List<Zone> zones, Previous previous,
            boolean selfieConsent) {
        Set<String> review = new LinkedHashSet<>();
        Set<String> reject = new LinkedHashSet<>();
        List<String> flags = new ArrayList<>();
        UUID zoneId = null;
        Integer distance = null;
        Boolean wifi = null;
        Boolean ip = null;
        boolean located = GeoMath.validCoordinate(s.latitude(), s.longitude());

        // --- spoofing / integrity (NFR-ATT-009)
        boolean spoof = false;
        if (Boolean.TRUE.equals(s.mockLocation())) {
            flags.add("MOCK_PROVIDER");
            spoof = true;
            add(p.spoofAction(), MOCK_LOCATION, review, reject);
        }
        if (Boolean.TRUE.equals(s.rooted())) {
            flags.add("ROOTED");
            add(p.spoofAction(), ROOTED_DEVICE, review, reject);
        }
        if (located && s.accuracyM() != null && s.accuracyM() <= 0) {
            flags.add("ZERO_ACCURACY");
            review.add(SUSPICIOUS_ACCURACY);
        }
        if (located && previous != null) {
            Instant now = s.clientCapturedAt() != null ? s.clientCapturedAt() : s.serverAt();
            double metres = GeoMath.distanceMeters(previous.latitude(), previous.longitude(), s.latitude(),
                    s.longitude());
            double hours = Math.max(Duration.between(previous.at(), now).abs().toMillis(), 1000) / 3_600_000d;
            if (metres > 1000 && metres / 1000 / hours > MAX_TRAVEL_KMH) {
                flags.add("IMPOSSIBLE_TRAVEL");
                spoof = true;
                add(p.spoofAction(), IMPOSSIBLE_TRAVEL, review, reject);
            }
        }

        // --- offline capture (the app stored it while without network)
        if (s.clientCapturedAt() != null) {
            if (s.clientCapturedAt().isAfter(s.serverAt().plusSeconds(120))) {
                review.add(CLIENT_CLOCK_AHEAD);
            } else if (Duration.between(s.clientCapturedAt(), s.serverAt()).toHours() >= p.offlineMaxHours()) {
                reject.add(OFFLINE_TOO_OLD);
            }
        }

        // --- zone (mobile) / IP (web)
        if (MOBILE.equals(s.channel()) && p.zoneMode() != ZoneMode.NONE) {
            boolean needGeo = p.zoneMode() != ZoneMode.WIFI;
            boolean needWifi = p.zoneMode() != ZoneMode.GEOFENCE;
            List<Zone> circles = zones.stream().filter(Zone::hasCircle).toList();
            List<Zone> networks = zones.stream().filter(Zone::hasNetworks).toList();
            boolean geoOk = false;
            if (needGeo && located) {
                for (Zone z : circles) {
                    double d = GeoMath.distanceMeters(z.latitude(), z.longitude(), s.latitude(), s.longitude());
                    if (distance == null || d < distance) {
                        distance = (int) Math.round(d);
                        zoneId = z.id();
                    }
                    geoOk |= d <= z.radiusM();
                }
            }
            boolean wifiOk = false;
            if (needWifi) {
                for (Zone z : networks) {
                    if (matches(z, s.ssid(), s.bssid())) {
                        wifiOk = true;
                        if (!geoOk) {
                            zoneId = z.id();
                        }
                        break;
                    }
                }
                wifi = wifiOk;
            }
            boolean inside = switch (p.zoneMode()) {
                case GEOFENCE -> geoOk;
                case WIFI -> wifiOk;
                case GEOFENCE_OR_WIFI -> geoOk || wifiOk;
                case GEOFENCE_AND_WIFI -> geoOk && wifiOk;
                case NONE -> true;
            };
            boolean noZone = switch (p.zoneMode()) {
                case GEOFENCE -> circles.isEmpty();
                case WIFI -> networks.isEmpty();
                case GEOFENCE_OR_WIFI -> circles.isEmpty() && networks.isEmpty();
                case GEOFENCE_AND_WIFI -> circles.isEmpty() || networks.isEmpty();
                case NONE -> false;
            };
            if (noZone) {
                review.add(NO_ZONE);
            } else if (!inside) {
                if (needGeo && !located && !wifiOk) {
                    add(p.outsideAction(), NO_LOCATION, review, reject);
                } else if (p.zoneMode() == ZoneMode.WIFI || p.zoneMode() == ZoneMode.GEOFENCE_AND_WIFI && geoOk) {
                    add(p.outsideAction(), WIFI_NOT_ALLOWED, review, reject);
                } else {
                    add(p.outsideAction(), OUTSIDE_ZONE, review, reject);
                }
            }
            if (located && s.accuracyM() != null && p.maxAccuracyM() > 0 && s.accuracyM() > p.maxAccuracyM()
                    && !wifiOk) {
                review.add(LOW_ACCURACY);
            }
        }
        if (WEB.equals(s.channel()) && p.ipRanges() != null && !p.ipRanges().isEmpty()) {
            ip = IpRanges.allowed(s.ip(), p.ipRanges());
            if (!ip) {
                add(p.outsideAction(), IP_NOT_ALLOWED, review, reject);
            }
        }

        // --- selfie (mobile)
        if (MOBILE.equals(s.channel())) {
            if (p.selfieRequired() && !selfieConsent) {
                review.add(SELFIE_NO_CONSENT);
            } else if (p.selfieRequired() && !s.selfie()) {
                reject.add(SELFIE_MISSING);
            }
            if (s.selfie() && p.livenessRequired() && !Boolean.TRUE.equals(s.livenessPassed())) {
                review.add(LIVENESS_FAILED);
            }
        }

        List<String> reasons = new ArrayList<>(reject);
        review.stream().filter(r -> !reject.contains(r)).forEach(reasons::add);
        Outcome o = !reject.isEmpty() ? Outcome.REJECTED : !review.isEmpty() ? Outcome.REVIEW : Outcome.ACCEPTED;
        return new Evaluation(o, List.copyOf(reasons), zoneId, distance, wifi, ip, spoof, List.copyOf(flags));
    }

    private static void add(Action a, String reason, Set<String> review, Set<String> reject) {
        (a == Action.REJECT ? reject : review).add(reason);
    }

    private static boolean matches(Zone z, String ssid, String bssid) {
        String b = normaliseBssid(bssid);
        if (b != null && z.bssids().contains(b)) {
            return true;
        }
        // an SSID alone is weak evidence (anyone can name a hotspot): it counts only for zones without BSSIDs
        return ssid != null && z.bssids().isEmpty() && z.ssids().contains(ssid.strip());
    }

    /** Lower-case {@code aa:bb:cc:dd:ee:ff}, else null. */
    public static String normaliseBssid(String raw) {
        if (raw == null) {
            return null;
        }
        String b = raw.strip().toLowerCase(Locale.ROOT).replace('-', ':');
        return b.matches("^([0-9a-f]{2}:){5}[0-9a-f]{2}$") ? b : null;
    }
}
