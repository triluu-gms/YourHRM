package vn.yourhrm.attendance.internal.application.privacy;

import java.util.Base64;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.attendance.internal.infra.AttCipher;
import vn.yourhrm.attendance.internal.infra.AttTransactional;
import vn.yourhrm.attendance.internal.infra.privacy.AttendanceExportStore;
import vn.yourhrm.attendance.internal.infra.privacy.AttendanceExportStore.SealedCapture;
import vn.yourhrm.attendance.internal.infra.privacy.AttendanceExportStore.SealedLeave;
import vn.yourhrm.attendance.internal.infra.privacy.AttendanceExportStore.SealedSelfie;
import vn.yourhrm.saas.api.TenantExportContributor;

/**
 * P2C Dev3 (BR-SAAS-018, D-dev2-02): the clear values of the {@code att} columns the platform export cannot read, so
 * the tenant (the controller) gets all of its T&amp;A data back at offboarding: the SI claim data of leave requests
 * (P3, sealed under the person's key), the GPS / IP of online check-ins and the selfie photos (Base64; purged rows have
 * none), and the two always-empty P2 columns of {@code att.raw_punch} (declared so that the manifest lists no omitted
 * P3 column). A value that cannot be opened (the person's key was shredded) is left out. Values never reach logs.
 */
final class AttendanceExportContributors {

    private AttendanceExportContributors() {
    }

    // column names as used for the AAD when sealing (LeaveRequestService, CheckInService)
    static final String GEO_COLUMN = "att.punch_capture.geo";
    static final String IP_COLUMN = "att.punch_capture.ip";
    static final String SELFIE_COLUMN = "att.punch_selfie.photo";

    static String open(AttCipher cipher, UUID tenant, UUID person, String column, byte[] sealed, Integer version) {
        if (sealed == null || version == null) {
            return null;
        }
        try {
            return cipher.decrypt(tenant, person, column, sealed, version);
        } catch (RuntimeException e) {
            return null; // crypto-shredded subject: nothing to give back
        }
    }

    @Component("attLeaveRequestExportContributor")
    static class LeaveRequests implements TenantExportContributor {

        private final AttendanceExportStore store;
        private final AttCipher cipher;

        LeaveRequests(AttendanceExportStore store, AttCipher cipher) {
            this.store = store;
            this.cipher = cipher;
        }

        @Override
        public String table() {
            return "att.leave_request";
        }

        @Override
        public Set<String> columns() {
            return Set.of("si_certificate_no_enc", "si_issuing_facility_enc", "si_diagnosis_category_enc",
                    "child_id_enc", "is_caesarean", "si_is_long_term_illness");
        }

        @Override
        @AttTransactional(readOnly = true)
        public Map<UUID, Map<String, Object>> values(UUID tenantId, Collection<UUID> rowIds) {
            Map<UUID, Map<String, Object>> out = new HashMap<>();
            for (SealedLeave l : store.leaveRequests(tenantId, rowIds)) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("si_certificate_no_enc", open(cipher, tenantId, l.personId(), "si_certificate_no_enc",
                        l.certificateNo(), l.keyVersion()));
                m.put("si_issuing_facility_enc", open(cipher, tenantId, l.personId(), "si_issuing_facility_enc",
                        l.issuingFacility(), l.keyVersion()));
                m.put("si_diagnosis_category_enc", open(cipher, tenantId, l.personId(), "si_diagnosis_category_enc",
                        l.diagnosisCategory(), l.keyVersion()));
                m.put("child_id_enc", open(cipher, tenantId, l.personId(), "child_id_enc", l.childId(),
                        l.keyVersion()));
                m.put("is_caesarean", l.caesarean());
                m.put("si_is_long_term_illness", l.longTermIllness());
                out.put(l.id(), m);
            }
            return out;
        }
    }

    @Component("attPunchCaptureExportContributor")
    static class Captures implements TenantExportContributor {

        private final AttendanceExportStore store;
        private final AttCipher cipher;

        Captures(AttendanceExportStore store, AttCipher cipher) {
            this.store = store;
            this.cipher = cipher;
        }

        @Override
        public String table() {
            return "att.punch_capture";
        }

        @Override
        public Set<String> columns() {
            return Set.of("geo_enc", "ip_enc");
        }

        @Override
        @AttTransactional(readOnly = true)
        public Map<UUID, Map<String, Object>> values(UUID tenantId, Collection<UUID> rowIds) {
            Map<UUID, Map<String, Object>> out = new HashMap<>();
            for (SealedCapture c : store.captures(tenantId, rowIds)) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("geo_enc", open(cipher, tenantId, c.personId(), GEO_COLUMN, c.geo(), c.keyVersion()));
                m.put("ip_enc", open(cipher, tenantId, c.personId(), IP_COLUMN, c.ip(), c.keyVersion()));
                out.put(c.id(), m);
            }
            return out;
        }
    }

    @Component("attPunchSelfieExportContributor")
    static class Selfies implements TenantExportContributor {

        private final AttendanceExportStore store;
        private final AttCipher cipher;

        Selfies(AttendanceExportStore store, AttCipher cipher) {
            this.store = store;
            this.cipher = cipher;
        }

        @Override
        public String table() {
            return "att.punch_selfie";
        }

        @Override
        public Set<String> columns() {
            return Set.of("photo_enc");
        }

        @Override
        @AttTransactional(readOnly = true)
        public Map<UUID, Map<String, Object>> values(UUID tenantId, Collection<UUID> rowIds) {
            Map<UUID, Map<String, Object>> out = new HashMap<>();
            for (SealedSelfie s : store.selfies(tenantId, rowIds)) {
                String photo = null;
                if (s.photo() != null) {
                    try {
                        photo = Base64.getEncoder().encodeToString(cipher.decryptBytes(tenantId, s.personId(),
                                SELFIE_COLUMN, s.photo(), s.keyVersion()));
                    } catch (RuntimeException e) {
                        photo = null;
                    }
                }
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("photo_enc", photo);
                out.put(s.id(), m);
            }
            return out;
        }
    }

    /** {@code att.raw_punch.geo_enc / photo_ref_enc} stay NULL (raw_punch_p2_ck): declared, never valued. */
    @Component("attRawPunchExportContributor")
    static class RawPunches implements TenantExportContributor {

        @Override
        public String table() {
            return "att.raw_punch";
        }

        @Override
        public Set<String> columns() {
            return Set.of("geo_enc", "photo_ref_enc");
        }

        @Override
        public Map<UUID, Map<String, Object>> values(UUID tenantId, Collection<UUID> rowIds) {
            return Map.of();
        }
    }
}
