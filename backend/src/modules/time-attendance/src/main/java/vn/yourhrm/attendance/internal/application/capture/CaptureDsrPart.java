package vn.yourhrm.attendance.internal.application.capture;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.attendance.internal.infra.AttCipher;
import vn.yourhrm.attendance.internal.infra.capture.CaptureStore;
import vn.yourhrm.attendance.internal.infra.capture.CaptureStore.CaptureRow;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * The online time capture part of T&amp;A's data-subject request (BR-SAAS-081, NFR-ATT-008), called by the module-wide
 * handler {@code AttendanceDsrHandler} (D-ta-int-06; it replaced the former {@code CaptureDsrHandler}): the check-in
 * attempts with their decrypted GPS position / IP and the selfie metadata (the photo itself is not put into the
 * package: the subject may ask the DPO for it, it is read with {@code GET /check-ins/{id}/selfie}); erasure purges the
 * consent-based values at once (GPS, IP, selfie photos: the same purge as the retention job).
 *
 * <p>Runs inside the caller's {@code att} transaction.
 */
@Component
public class CaptureDsrPart {

    /** Columns erased by {@link #erase}. */
    public static final List<String> CLEARED = List.of("att.punch_capture.geo_enc", "att.punch_capture.ip_enc",
            "att.punch_selfie.photo_enc");

    /** What {@link #erase} did. */
    public record Erased(int captures, int selfies) {
    }

    private final CaptureStore store;
    private final AttCipher cipher;

    CaptureDsrPart(CaptureStore store, AttCipher cipher) {
        this.store = store;
        this.cipher = cipher;
    }

    /** The person's check-in captures, sealed values decrypted; unreadable values add a warning. */
    public List<Map<String, Object>> export(UUID personId, List<String> warnings) {
        UUID tenant = TenantContext.current().tenantId();
        List<CaptureRow> captures = store.capturesOfPerson(personId);
        Map<UUID, Object[]> selfies = store.selfiesOfPerson(personId);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (CaptureRow c : captures) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", c.id());
            m.put("employmentId", c.employmentId());
            m.put("channel", c.channel());
            m.put("capturedAt", c.capturedAt());
            m.put("clientCapturedAt", c.clientCapturedAt());
            m.put("direction", c.direction());
            m.put("outcome", c.outcome());
            m.put("reasons", c.reasons());
            m.put("distanceM", c.distanceM());
            m.put("accuracyM", c.accuracyM());
            m.put("wifiMatched", c.wifiMatched());
            m.put("mockLocation", c.mockLocation());
            m.put("integrityFlags", c.integrityFlags());
            m.put("reviewStatus", c.reviewStatus());
            m.put("reviewNote", c.reviewNote());
            m.put("purgeAfter", c.purgeAfter());
            store.sealed(c.id()).ifPresent(s -> {
                try {
                    double[] g = CheckInService.parseGeo(cipher.decrypt(tenant, (UUID) s[3], CheckInService.GEO_COLUMN,
                            (byte[]) s[0], s[2] == null ? 0 : (Integer) s[2]));
                    if (g != null) {
                        m.put("latitude", g[0]);
                        m.put("longitude", g[1]);
                    }
                    m.put("ipAddress", cipher.decrypt(tenant, (UUID) s[3], CheckInService.IP_COLUMN, (byte[]) s[1],
                            s[2] == null ? 0 : (Integer) s[2]));
                } catch (RuntimeException e) {
                    warnings.add("capture " + c.id() + ": sealed values could not be read (key destroyed?)");
                }
            });
            Object[] selfie = selfies.get(c.id());
            if (selfie != null) {
                m.put("selfie", Map.of("contentType", selfie[0], "byteSize", selfie[1],
                        "livenessPassed", String.valueOf(selfie[2]), "retainUntil", String.valueOf(selfie[3]),
                        "purged", selfie[4]));
            }
            rows.add(m);
        }
        return rows;
    }

    /** Purges the person's GPS / IP and selfie photos now. */
    public Erased erase(UUID personId) {
        return new Erased(store.purgeCapturesOfPerson(personId), store.purgeSelfiesOfPerson(personId));
    }
}
