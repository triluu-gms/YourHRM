package vn.yourhrm.attendance.internal.infra.privacy;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.attendance.internal.infra.AttDb;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Reads of the data-subject request handler of T&amp;A (D-ta-int-06): the person's employments known to T&amp;A and,
 * per record group, every row of those employments as JSON (sealed P3 columns and technical keys left out; the SI
 * claim values are read sealed and decrypted by the handler), and the legal-hold rows ({@code att.dsr_retention_hold}).
 */
@Component
public class AttendanceDsrStore {

    /** A record group: export section name, table, employment column, columns left out, order. */
    public record Section(String name, String table, String employmentColumn, List<String> excluded, String orderBy) {
    }

    /** Record groups exported (lượt chấm, bảng công, phép, BHXH, OT, công tác / WFH ...); fixed, no user input. */
    public static final List<Section> SECTIONS = List.of(
            new Section("att.raw_punch", "att.raw_punch", "employment_id",
                    List.of("geo_enc", "photo_ref_enc", "dedup_key"), "punch_at, id"),
            new Section("att.daily_timesheet", "att.daily_timesheet", "employment_id",
                    List.of("calc_inputs_hash"), "work_date"),
            new Section("att.timesheet_correction", "att.timesheet_correction", "employment_id", List.of(),
                    "work_date, created_at"),
            new Section("att.timesheet_confirmation", "att.timesheet_confirmation", "employment_id", List.of(),
                    "created_at"),
            new Section("att.leave_request", "att.leave_request", "employment_id",
                    List.of("si_certificate_no_enc", "si_issuing_facility_enc", "si_diagnosis_category_enc",
                            "child_id_enc", "slot_range"), "start_date, created_at"),
            new Section("att.leave_cancellation", "att.leave_cancellation", "employment_id", List.of(), "created_at"),
            new Section("att.leave_balance_ledger", "att.leave_balance_ledger", "employment_id", List.of(),
                    "txn_date, created_at"),
            new Section("att.overtime_request", "att.overtime_request", "employment_id", List.of(),
                    "work_date, created_at"),
            new Section("att.overtime_result", "att.overtime_result", "employment_id", List.of(), "work_date"),
            new Section("att.toil_ledger", "att.toil_ledger", "employment_id", List.of(), "txn_date, created_at"),
            new Section("att.business_trip", "att.business_trip", "employment_id", List.of(), "start_date"),
            new Section("att.remote_work_request", "att.remote_work_request", "employment_id", List.of(),
                    "start_date"),
            new Section("att.menstrual_break_day", "att.menstrual_break_day", "employment_id", List.of(),
                    "work_date"));

    /** An employment of the person as T&amp;A knows it. */
    public record Employment(UUID employmentId, UUID legalEntityId, LocalDate hireDate, LocalDate terminationDate,
            String status) {

        public boolean live() {
            return !"TERMINATED".equals(status) && !"CANCELLED".equals(status);
        }
    }

    /** Sealed SI claim values of a leave request (subject key of {@code personId}). */
    public record SealedSiClaim(UUID requestId, UUID personId, int keyVersion, byte[] certificateNo,
            byte[] issuingFacility, byte[] diagnosisCategory, byte[] childId) {
    }

    private final AttDb db;
    private final JsonMapper json;

    public AttendanceDsrStore(AttDb db, JsonMapper json) {
        this.db = db;
        this.json = json;
    }

    private static String[] ids(List<UUID> ids) {
        return ids.stream().map(UUID::toString).toArray(String[]::new);
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    public List<Employment> employmentsOfPerson(UUID personId) {
        return db.jdbc().sql("""
                        select employment_id, legal_entity_id, hire_date, termination_date, status
                          from att.ext_hr_employment where tenant_id = :t and person_id = :p
                         order by hire_date, employment_id""")
                .param("t", tenant()).param("p", personId)
                .query((rs, n) -> new Employment(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, LocalDate.class), rs.getObject(4, LocalDate.class), rs.getString(5)))
                .list();
    }

    /** Every row of the section for the employments, as JSON objects. */
    public List<Map<String, Object>> rows(Section s, List<UUID> employments) {
        if (employments.isEmpty()) {
            return List.of();
        }
        List<String> texts = db.jdbc().sql("select (to_jsonb(x) - cast(:ex as text[]) - 'tenant_id')::text from "
                        + s.table() + " x where x.tenant_id = :t and x." + s.employmentColumn()
                        + " = any(cast(:e as uuid[])) order by " + s.orderBy())
                .param("ex", s.excluded().toArray(String[]::new)).param("t", tenant())
                .param("e", ids(employments)).query(String.class).list();
        TypeReference<Map<String, Object>> type = new TypeReference<>() {
        };
        return texts.stream().map(t -> json.readValue(t, type)).toList();
    }

    /** Leave requests of the employments with sealed SI claim values. */
    public List<SealedSiClaim> siClaims(List<UUID> employments) {
        if (employments.isEmpty()) {
            return List.of();
        }
        return db.jdbc().sql("""
                        select id, person_id, subject_key_version, si_certificate_no_enc, si_issuing_facility_enc,
                               si_diagnosis_category_enc, child_id_enc
                          from att.leave_request
                         where tenant_id = :t and employment_id = any(cast(:e as uuid[]))
                           and (si_certificate_no_enc is not null or si_issuing_facility_enc is not null
                                or si_diagnosis_category_enc is not null or child_id_enc is not null)
                         order by start_date, id""")
                .param("t", tenant()).param("e", ids(employments))
                .query((rs, n) -> new SealedSiClaim(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getInt(3), rs.getBytes(4), rs.getBytes(5), rs.getBytes(6), rs.getBytes(7)))
                .list();
    }

    /** Count of the person's punch captures (online check-ins), also without an employment in the projection. */
    public long capturesOfPerson(UUID personId) {
        return db.jdbc().sql("select count(*) from att.punch_capture where tenant_id = :t and person_id = :p")
                .param("t", tenant()).param("p", personId).query(Long.class).single();
    }

    /** The legal hold already recorded for the request (a retried erasure). */
    public Optional<LocalDate[]> hold(UUID requestId) {
        return db.jdbc().sql("""
                        select retained_until from att.dsr_retention_hold where tenant_id = :t and request_id = :r""")
                .param("t", tenant()).param("r", requestId)
                .query((rs, n) -> new LocalDate[] {rs.getObject(1, LocalDate.class)}).optional();
    }

    public void insertHold(UUID personId, UUID requestId, String requestRef, LocalDate retainedUntil,
            LocalDate lastEnd, List<String> cleared, List<String> retained) {
        db.jdbc().sql("""
                        insert into att.dsr_retention_hold (tenant_id, person_id, request_id, request_ref,
                               retained_until, last_employment_end, cleared, retained, created_by)
                        values (:t, :p, :r, :ref, :until, :end, :cleared, :retained, :by)
                        on conflict (tenant_id, request_id) do nothing""")
                .param("t", tenant()).param("p", personId).param("r", requestId).param("ref", requestRef)
                .param("until", retainedUntil).param("end", lastEnd).param("cleared", cleared.toArray(String[]::new))
                .param("retained", retained.toArray(String[]::new))
                .param("by", TenantContext.current().userAccountId()).update();
    }
}
