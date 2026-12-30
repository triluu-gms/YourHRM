package vn.yourhrm.attendance.internal.infra.privacy;

import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.attendance.internal.infra.AttDb;

/**
 * P2C Dev3 (BR-SAAS-018): reads of the sealed / P3 columns of {@code att} for the full tenant export, by row id, in the
 * bound tenant (RLS + explicit tenant filter). Rows of another tenant are never returned.
 */
@Component
public class AttendanceExportStore {

    private final AttDb db;

    public AttendanceExportStore(AttDb db) {
        this.db = db;
    }

    public record SealedLeave(UUID id, UUID personId, int keyVersion, byte[] certificateNo, byte[] issuingFacility,
            byte[] diagnosisCategory, byte[] childId, Boolean caesarean, Boolean longTermIllness) {
    }

    public record SealedCapture(UUID id, UUID personId, Integer keyVersion, byte[] geo, byte[] ip) {
    }

    public record SealedSelfie(UUID id, UUID personId, int keyVersion, byte[] photo) {
    }

    private static UUID[] ids(Collection<UUID> ids) {
        return ids.toArray(UUID[]::new);
    }

    private static Boolean bool(java.sql.ResultSet rs, String col) throws java.sql.SQLException {
        boolean b = rs.getBoolean(col);
        return rs.wasNull() ? null : b;
    }

    public List<SealedLeave> leaveRequests(UUID tenant, Collection<UUID> rowIds) {
        return db.jdbc().sql("""
                        select id, person_id, subject_key_version, si_certificate_no_enc, si_issuing_facility_enc,
                               si_diagnosis_category_enc, child_id_enc, is_caesarean, si_is_long_term_illness
                          from att.leave_request where tenant_id = :t and id = any(cast(:ids as uuid[]))""")
                .param("t", tenant).param("ids", ids(rowIds))
                .query((rs, n) -> new SealedLeave(rs.getObject("id", UUID.class), rs.getObject("person_id", UUID.class),
                        rs.getInt("subject_key_version"), rs.getBytes("si_certificate_no_enc"),
                        rs.getBytes("si_issuing_facility_enc"), rs.getBytes("si_diagnosis_category_enc"),
                        rs.getBytes("child_id_enc"), bool(rs, "is_caesarean"), bool(rs, "si_is_long_term_illness")))
                .list();
    }

    public List<SealedCapture> captures(UUID tenant, Collection<UUID> rowIds) {
        return db.jdbc().sql("""
                        select id, person_id, key_version, geo_enc, ip_enc
                          from att.punch_capture where tenant_id = :t and id = any(cast(:ids as uuid[]))""")
                .param("t", tenant).param("ids", ids(rowIds))
                .query((rs, n) -> {
                    int kv = rs.getInt("key_version");
                    Integer keyVersion = rs.wasNull() ? null : kv;
                    return new SealedCapture(rs.getObject("id", UUID.class), rs.getObject("person_id", UUID.class),
                            keyVersion, rs.getBytes("geo_enc"), rs.getBytes("ip_enc"));
                })
                .list();
    }

    public List<SealedSelfie> selfies(UUID tenant, Collection<UUID> rowIds) {
        return db.jdbc().sql("""
                        select id, person_id, key_version, photo_enc
                          from att.punch_selfie where tenant_id = :t and id = any(cast(:ids as uuid[]))""")
                .param("t", tenant).param("ids", ids(rowIds))
                .query((rs, n) -> new SealedSelfie(rs.getObject("id", UUID.class),
                        rs.getObject("person_id", UUID.class), rs.getInt("key_version"), rs.getBytes("photo_enc")))
                .list();
    }
}
