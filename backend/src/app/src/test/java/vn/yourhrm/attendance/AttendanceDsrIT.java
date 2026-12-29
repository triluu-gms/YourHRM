package vn.yourhrm.attendance;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.privacy.DataSubjectRequestHandler;
import vn.yourhrm.shared.common.privacy.DataSubjectRequestHandler.Request;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.TestLegalParameters;

/**
 * Dev2 ta-p2-r2, D-ta-int-06: one DSR handler for module {@code att} exports punches, timesheets, leave with the SI
 * claim data decrypted, the leave ledger and the online check-ins of the person; erasure purges the consent-based
 * values and keeps the attendance records RETAINED_LEGAL, recorded once per request in {@code att.dsr_retention_hold}
 * with the end of the statutory retention when the employments have ended.
 */
class AttendanceDsrIT extends TaPhase2Dev4Base {

    @Autowired
    List<DataSubjectRequestHandler> handlers;

    DataSubjectRequestHandler att() {
        List<DataSubjectRequestHandler> att = handlers.stream().filter(h -> "att".equals(h.module())).toList();
        assertThat(att).as("one att handler (fanout_status key)").hasSize(1);
        return att.getFirst();
    }

    static <T> T dsr(World w, java.util.concurrent.Callable<T> op) throws Exception {
        return TenantContext.callWith(new TenantContext(w.tenant(), null, "dsr", null, null), op);
    }

    @Test
    void oneHandlerExportsEveryAttendanceRecordAndErasureKeepsThemRetainedLegal() throws Exception {
        World w = world("att-r2-dsr");
        ADMIN.update("update att.leave_type set requires_attachment = false where tenant_id = ? and code = 'SICK'",
                w.tenant());
        UUID sick = leave(w, w.ess(), """
                {"leaveTypeCode":"SICK","startDate":"%s","endDate":"%s","siClaim":{"certificateType":"C65",
                 "certificateNo":"SO123456789","diagnosisCategory":"J10","treatmentType":"OUTPATIENT"}}"""
                .formatted(MON, MON.plusDays(1)));
        approve(w, sick);
        punch(w, w.e(), MON.plusDays(2), "08:00", "IN");
        punch(w, w.e(), MON.plusDays(2), "17:00", "OUT");
        recompute(w, w.e(), MON, MON.plusDays(4));

        DataSubjectRequestHandler att = att();
        UUID person = w.emp().personId();
        var export = dsr(w, () -> att.export(new Request(Ids.newId(), "DSR-A", "PERSON", person)));
        assertThat(export.status()).isEqualTo(DataSubjectRequestHandler.DONE);
        Map<String, List<Map<String, Object>>> data = export.data();
        assertThat(data).containsKeys("att.ext_hr_employment", "att.raw_punch", "att.daily_timesheet",
                "att.leave_request", "att.leave_request.si_claim");
        assertThat(data.get("att.raw_punch")).hasSize(2).allSatisfy(r -> assertThat(r)
                .doesNotContainKeys("geo_enc", "photo_ref_enc", "dedup_key", "tenant_id"));
        assertThat(data.get("att.daily_timesheet")).hasSizeGreaterThanOrEqualTo(3);
        assertThat(data.get("att.leave_request")).hasSize(1).first().satisfies(r -> assertThat(r)
                .containsEntry("si_certificate_no_last4", "6789").doesNotContainKey("si_certificate_no_enc"));
        assertThat(data.get("att.leave_request.si_claim")).first().satisfies(r -> assertThat(r)
                .containsEntry("leaveRequestId", sick).containsEntry("certificateNo", "SO123456789")
                .containsEntry("diagnosisCategory", "J10"));
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where tenant_id = ? and action = 'DSR_EXPORT'
                   and object_type = 'person'""", Integer.class, w.tenant())).isEqualTo(1);

        // erasure while the employment is live: RETAINED_LEGAL, the end of the retention is not known yet
        UUID req = Ids.newId();
        var outcome = dsr(w, () -> att.erase(new Request(req, "DSR-E1", "PERSON", person)));
        assertThat(outcome.status()).isEqualTo(DataSubjectRequestHandler.RETAINED_LEGAL);
        assertThat(outcome.retainedUntil()).isNull();
        assertThat(outcome.retained()).contains("att.raw_punch", "att.daily_timesheet");
        assertThat(outcome.cleared()).contains("att.punch_capture.geo_enc", "att.punch_selfie.photo_enc");
        assertThat(ADMIN.queryForObject("select count(*) from att.raw_punch where tenant_id = ?", Integer.class,
                w.tenant())).isEqualTo(2);
        assertThat(ADMIN.queryForObject("select si_certificate_no_enc is not null from att.leave_request where id = ?",
                Boolean.class, sick)).isTrue();
        // the bus retries a request: still one hold
        dsr(w, () -> att.erase(new Request(req, "DSR-E1", "PERSON", person)));
        assertThat(ADMIN.queryForList("""
                select status || ':' || coalesce(retained_until::text, '-') from att.dsr_retention_hold
                 where tenant_id = ? and person_id = ?""", String.class, w.tenant(), person))
                .containsExactly("RETAINED_LEGAL:-");

        // after the employment ended: retained until the end + the statutory years ([verify-legal] parameter)
        LocalDate end = LocalDate.of(2026, 6, 30);
        ADMIN.update("""
                update att.ext_hr_employment set status = 'TERMINATED', termination_date = ?, last_working_date = ?
                 where tenant_id = ? and employment_id = ?""", end, end, w.tenant(), w.e());
        TestLegalParameters.define(w.tenant(), "privacy.retention.labour_records_years", 10);
        var later = dsr(w, () -> att.erase(new Request(Ids.newId(), "DSR-E2", "PERSON", person)));
        assertThat(later.status()).isEqualTo(DataSubjectRequestHandler.RETAINED_LEGAL);
        assertThat(later.retainedUntil()).isEqualTo(end.plusYears(10));
        assertThat(ADMIN.queryForObject("""
                select count(*) from att.dsr_retention_hold where tenant_id = ? and retained_until = ?""",
                Integer.class, w.tenant(), end.plusYears(10))).isEqualTo(1);

        // a person T&A knows nothing of
        Request nobody = new Request(Ids.newId(), "DSR-X", "PERSON", Ids.newId());
        assertThat(dsr(w, () -> att.export(nobody)).status()).isEqualTo(DataSubjectRequestHandler.NOT_APPLICABLE);
        assertThat(dsr(w, () -> att.erase(nobody)).status()).isEqualTo(DataSubjectRequestHandler.NOT_APPLICABLE);
    }
}
