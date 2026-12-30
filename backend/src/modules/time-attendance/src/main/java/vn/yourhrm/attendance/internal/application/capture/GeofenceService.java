package vn.yourhrm.attendance.internal.application.capture;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.internal.domain.capture.CheckInRules;
import vn.yourhrm.attendance.internal.infra.AttTransactional;
import vn.yourhrm.attendance.internal.infra.capture.CaptureStore;
import vn.yourhrm.attendance.internal.infra.capture.CaptureStore.GeofenceData;
import vn.yourhrm.attendance.internal.infra.capture.CaptureStore.GeofenceRow;
import vn.yourhrm.attendance.internal.infra.capture.CaptureStore.Wifi;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Check-in zones (BR-ATT-023): a centre + radius per legal entity / location (or the location's own coordinates from
 * Core when the zone gives none) and the allowed Wi-Fi networks. Workplace coordinates are not personal data; changes
 * are in the row audit.
 */
@Service
public class GeofenceService {

    public record WifiInput(String ssid, String bssid) {
    }

    public record GeofenceInput(String code, String name, UUID legalEntityId, UUID locationId, BigDecimal latitude,
            BigDecimal longitude, Integer radiusM, String status, List<WifiInput> wifi) {
    }

    private final CaptureStore store;
    private final AuthorizationService authz;
    private final BusinessClock clock;

    public GeofenceService(CaptureStore store, AuthorizationService authz, BusinessClock clock) {
        this.store = store;
        this.authz = authz;
        this.clock = clock;
    }

    @AttTransactional(readOnly = true)
    public List<GeofenceRow> list(UUID legalEntityId) {
        return store.geofences(authz.scopeFor(AttendancePermissions.GEOFENCE_VIEW, clock.today()), legalEntityId);
    }

    @AttTransactional(readOnly = true)
    public GeofenceRow get(UUID id) {
        return visible(id, AttendancePermissions.GEOFENCE_VIEW);
    }

    @AttTransactional
    public GeofenceRow create(GeofenceInput in) {
        GeofenceData d = validate(in);
        UUID id = store.insertGeofence(d);
        store.replaceWifi(id, wifi(in.wifi()));
        return store.geofence(id).orElseThrow();
    }

    @AttTransactional
    public GeofenceRow update(UUID id, int version, GeofenceInput in) {
        visible(id, AttendancePermissions.GEOFENCE_UPDATE);
        GeofenceData d = validate(in);
        if (!store.updateGeofence(id, version, d)) {
            throw ApiException.conflict("stale-version", "The zone was changed by someone else; reload it");
        }
        store.replaceWifi(id, wifi(in.wifi()));
        return store.geofence(id).orElseThrow();
    }

    private GeofenceRow visible(UUID id, String permission) {
        GeofenceRow g = store.geofence(id).orElseThrow(() -> ApiException.notFound("Check-in zone", id));
        if (!authz.scopeFor(permission, clock.today()).covers(g.legalEntityId(), null, g.locationId(), null)) {
            throw ApiException.notFound("Check-in zone", id);
        }
        return g;
    }

    private GeofenceData validate(GeofenceInput in) {
        String code = in.code() == null ? "" : in.code().strip().toUpperCase(Locale.ROOT);
        if (!code.matches("^[A-Z0-9_.-]{1,40}$")) {
            throw ApiException.unprocessable("invalid-code", "The code is 1-40 letters, digits, _ . -");
        }
        String name = in.name() == null ? "" : in.name().strip();
        if (name.isEmpty() || name.length() > 200) {
            throw ApiException.unprocessable("invalid-name", "The name is 1-200 characters");
        }
        if (in.legalEntityId() == null) {
            throw ApiException.unprocessable("legal-entity-required", "legalEntityId");
        }
        if (!authz.scopeFor(AttendancePermissions.GEOFENCE_UPDATE, clock.today()).covers(in.legalEntityId(), null,
                in.locationId(), null)) {
            throw ApiException.unprocessable("legal-entity-not-in-scope", "legalEntityId");
        }
        if ((in.latitude() == null) != (in.longitude() == null)) {
            throw ApiException.unprocessable("invalid-centre", "Give both latitude and longitude, or neither");
        }
        if (in.latitude() != null && (in.latitude().abs().compareTo(BigDecimal.valueOf(90)) > 0
                || in.longitude().abs().compareTo(BigDecimal.valueOf(180)) > 0)) {
            throw ApiException.unprocessable("invalid-centre", "Latitude is -90..90, longitude -180..180");
        }
        if (in.latitude() != null && in.radiusM() == null) {
            throw ApiException.unprocessable("radius-required", "A zone with a centre needs a radius");
        }
        if (in.radiusM() != null && (in.radiusM() < 10 || in.radiusM() > 5000)) {
            throw ApiException.unprocessable("invalid-radius", "The radius is 10-5000 metres");
        }
        if (in.latitude() == null && in.radiusM() != null && in.locationId() == null) {
            throw ApiException.unprocessable("location-required",
                    "A radius without a centre uses the location's coordinates: give the location");
        }
        boolean hasWifi = in.wifi() != null && !in.wifi().isEmpty();
        if (in.radiusM() == null && !hasWifi && in.locationId() == null) {
            throw ApiException.unprocessable("empty-zone", "A zone needs a centre + radius, a location or a Wi-Fi");
        }
        String status = in.status() == null ? "ACTIVE" : in.status().strip().toUpperCase(Locale.ROOT);
        if (!status.equals("ACTIVE") && !status.equals("INACTIVE")) {
            throw ApiException.unprocessable("invalid-status", "ACTIVE or INACTIVE");
        }
        return new GeofenceData(code, name, in.legalEntityId(), in.locationId(), scale(in.latitude()),
                scale(in.longitude()), in.radiusM(), status);
    }

    private static BigDecimal scale(BigDecimal v) {
        return v == null ? null : v.setScale(6, RoundingMode.HALF_UP);
    }

    private static List<Wifi> wifi(List<WifiInput> in) {
        List<Wifi> out = new ArrayList<>();
        if (in == null) {
            return out;
        }
        if (in.size() > 50) {
            throw ApiException.unprocessable("too-many-networks", "At most 50 networks per zone");
        }
        for (WifiInput w : in) {
            String ssid = w.ssid() == null || w.ssid().isBlank() ? null : w.ssid().strip();
            String bssid = null;
            if (w.bssid() != null && !w.bssid().isBlank()) {
                bssid = CheckInRules.normaliseBssid(w.bssid());
                if (bssid == null) {
                    throw ApiException.unprocessable("invalid-bssid", "A BSSID is aa:bb:cc:dd:ee:ff");
                }
            }
            if (ssid == null && bssid == null) {
                throw ApiException.unprocessable("invalid-network", "A network needs an SSID or a BSSID");
            }
            if (ssid != null && ssid.length() > 32) {
                throw ApiException.unprocessable("invalid-ssid", "An SSID is at most 32 characters");
            }
            out.add(new Wifi(null, ssid, bssid));
        }
        return out;
    }
}
