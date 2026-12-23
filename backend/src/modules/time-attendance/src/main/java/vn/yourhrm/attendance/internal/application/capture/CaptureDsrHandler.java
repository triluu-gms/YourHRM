package vn.yourhrm.attendance.internal.application.capture;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.attendance.internal.infra.AttCipher;
import vn.yourhrm.attendance.internal.infra.AttTransactional;
import vn.yourhrm.attendance.internal.infra.capture.CaptureStore;
import vn.yourhrm.attendance.internal.infra.capture.CaptureStore.CaptureRow;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;
import vn.yourhrm.shared.common.privacy.ConsentChecks;
import vn.yourhrm.shared.common.privacy.DataSubjectRequestHandler;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * T&amp;A's part of a data-subject request (BR-SAAS-081, NFR-ATT-008) for what online time capture keeps on a person:
 * the check-in attempts with their decrypted GPS position / IP, and the selfie metadata (the photo itself is not put
 * into the package: the subject may ask the DPO for it, it is read with {@code GET /check-ins/{id}/selfie}).
 *
 * <p>Erasure purges the consent-based values at once (GPS, IP, selfie photos: the same purge as the retention job).
 * The punches and the capture metadata (time, outcome, review) are attendance records the employer must keep for
 * inspection (VN-20, NFR-ATT-007, {@code [verify-legal]}), so the outcome is RETAINED_LEGAL. Raw punches and imports
 * of devices are not covered here: T&amp;A's other data waits for the module-wide handler (TA-INTEGRATE).
 */
@Component
class CaptureDsrHandler implements DataSubjectRequestHandler {

    private final CaptureStore store;
    private final AttCipher cipher;
    private final AuditLog audit;

    CaptureDsrHandler(CaptureStore store, AttCipher cipher, AuditLog audit) {
        this.store = store;
        this.cipher = cipher;
        this.audit = audit;
    }

    @Override
    public String module() {
        return "att";
    }

    @Override
    public Set<String> subjectTypes() {
        return Set.of(ConsentChecks.PERSON);
    }

    @Override
    @AttTransactional(readOnly = true)
    public ExportPart export(Request request) {
        UUID tenant = TenantContext.current().tenantId();
        List<CaptureRow> captures = store.capturesOfPerson(request.subjectId());
        Map<UUID, Object[]> selfies = store.selfiesOfPerson(request.subjectId());
        List<Map<String, Object>> rows = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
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
        audit.record(new BusinessAction("DSR_EXPORT", "att", "punch_capture", request.subjectId(), null,
                Map.of("request", String.valueOf(request.requestRef()), "captures", String.valueOf(rows.size()))));
        if (rows.isEmpty()) {
            return new ExportPart(NOT_APPLICABLE, Map.of(), null, List.of(), Instant.now());
        }
        return new ExportPart(DONE, Map.of("att.punch_capture", rows), null, warnings, Instant.now());
    }

    @Override
    @AttTransactional
    public Outcome erase(Request request) {
        List<CaptureRow> captures = store.capturesOfPerson(request.subjectId());
        if (captures.isEmpty()) {
            return new Outcome(NOT_APPLICABLE, null, null, List.of(), List.of(), null, Instant.now());
        }
        int geo = store.purgeCapturesOfPerson(request.subjectId());
        int photos = store.purgeSelfiesOfPerson(request.subjectId());
        audit.record(new BusinessAction("DSR_ERASE", "att", "punch_capture", request.subjectId(), null,
                Map.of("request", String.valueOf(request.requestRef()), "captures", String.valueOf(geo),
                        "selfies", String.valueOf(photos))));
        return new Outcome(RETAINED_LEGAL, "CAPTURE_SENSITIVE", null,
                List.of("att.punch_capture.geo_enc", "att.punch_capture.ip_enc", "att.punch_selfie.photo_enc"),
                List.of("att.punch_capture (time, outcome, review)", "att.raw_punch"),
                "Attendance records kept for labour inspection (NFR-ATT-007) [verify-legal]", Instant.now());
    }
}
