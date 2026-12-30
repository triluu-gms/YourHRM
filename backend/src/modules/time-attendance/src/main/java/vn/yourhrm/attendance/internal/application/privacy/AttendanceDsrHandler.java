package vn.yourhrm.attendance.internal.application.privacy;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.attendance.internal.application.AttendanceLegalParameters;
import vn.yourhrm.attendance.internal.application.capture.CaptureDsrPart;
import vn.yourhrm.attendance.internal.infra.AttCipher;
import vn.yourhrm.attendance.internal.infra.AttTransactional;
import vn.yourhrm.attendance.internal.infra.privacy.AttendanceDsrStore;
import vn.yourhrm.attendance.internal.infra.privacy.AttendanceDsrStore.Employment;
import vn.yourhrm.attendance.internal.infra.privacy.AttendanceDsrStore.SealedSiClaim;
import vn.yourhrm.attendance.internal.infra.privacy.AttendanceDsrStore.Section;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;
import vn.yourhrm.shared.common.legal.LegalParameters;
import vn.yourhrm.shared.common.privacy.ConsentChecks;
import vn.yourhrm.shared.common.privacy.DataSubjectRequestHandler;
import vn.yourhrm.shared.common.time.BusinessClock;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * The one data-subject-request handler of T&amp;A (D-ta-int-06, BR-SAAS-081; module key {@code att} of
 * {@code fanout_status}). It replaced the capture-only handler of phase 2 and covers what T&amp;A keeps on a person
 * through the person's employments ({@code att.ext_hr_employment}): punches, daily timesheets, corrections and
 * confirmations, leave requests with their SI claim data (decrypted, the subject's own P3), cancellations and the
 * leave ledger, overtime requests and results, TOIL, business trips and WFH, declared menstrual-break days, the
 * online check-ins with their GPS / IP / selfie metadata ({@link CaptureDsrPart}) and (P2C Dev7) the attendance
 * results handed to Payroll, ESS change and retro requests, OT cap ledger and detections, escalations, confirmation
 * notices, schedule / policy assignments, roster lines, shift swaps and the device enrolment mapping. Every table with
 * personal data and its treatment is in {@link AttendanceDsrCoverage} (checked against the schema by
 * {@code AttendanceDsrCoverageIT}). Rectification (RECTIFY) is MANUAL in the SaaS orchestration: corrections go through
 * the timesheet correction / leave screens, which keep their own audit.
 *
 * <p><b>Erasure</b>: the consent-based values (GPS, IP, selfie photos) are erased at once; every other record is an
 * attendance record the employer must keep for labour inspection and social insurance (VN-20, NFR-ATT-007,
 * {@code [verify-legal]}), so it is kept in status {@code RETAINED_LEGAL} until the end of the statutory retention:
 * latest employment end + {@value #LP_RETENTION_YEARS} years (the same legal parameter as People's labour records).
 * While an employment is live, or without the parameter, the end is unknown (null). The hold is recorded in
 * {@code att.dsr_retention_hold} (one row per request; a retried request is not recorded twice).
 */
@Component
class AttendanceDsrHandler implements DataSubjectRequestHandler {

    /** Years labour records are kept after the employment ended ({@code [verify-legal]}, shared with People). */
    static final String LP_RETENTION_YEARS = "privacy.retention.labour_records_years";

    /** Record groups kept on erasure (every RETAINED_LEGAL table of {@link AttendanceDsrCoverage}). */
    static final List<String> RETAINED = java.util.stream.Stream.concat(AttendanceDsrCoverage.retained().stream(),
            java.util.stream.Stream.of("att.punch_capture (time, outcome, review)")).toList();

    private final AttendanceDsrStore store;
    private final CaptureDsrPart captures;
    private final AttCipher cipher;
    private final AttendanceLegalParameters legal;
    private final AuditLog audit;
    private final BusinessClock clock;

    AttendanceDsrHandler(AttendanceDsrStore store, CaptureDsrPart captures, AttCipher cipher,
            AttendanceLegalParameters legal, AuditLog audit, BusinessClock clock) {
        this.store = store;
        this.captures = captures;
        this.cipher = cipher;
        this.legal = legal;
        this.audit = audit;
        this.clock = clock;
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
        UUID person = request.subjectId();
        List<Employment> employments = store.employmentsOfPerson(person);
        List<UUID> ids = employments.stream().map(Employment::employmentId).toList();
        List<String> warnings = new ArrayList<>();
        Map<String, List<Map<String, Object>>> data = new LinkedHashMap<>();
        if (!employments.isEmpty()) {
            data.put("att.ext_hr_employment", employments.stream().map(e -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("employmentId", e.employmentId());
                m.put("legalEntityId", e.legalEntityId());
                m.put("hireDate", e.hireDate());
                m.put("terminationDate", e.terminationDate());
                m.put("status", e.status());
                return m;
            }).toList());
        }
        for (Section s : AttendanceDsrStore.SECTIONS) {
            List<Map<String, Object>> rows = store.rows(s, ids);
            if (!rows.isEmpty()) {
                data.put(s.name(), rows);
            }
        }
        List<Map<String, Object>> si = siClaims(ids, warnings);
        if (!si.isEmpty()) {
            data.put("att.leave_request.si_claim", si);
        }
        List<Map<String, Object>> online = captures.export(person, warnings);
        if (!online.isEmpty()) {
            data.put("att.punch_capture", online);
        }
        Map<String, String> counts = new LinkedHashMap<>();
        counts.put("request", String.valueOf(request.requestRef()));
        data.forEach((k, v) -> counts.put(k, String.valueOf(v.size())));
        audit.record(new BusinessAction("DSR_EXPORT", "att", "person", person, null, counts));
        if (data.isEmpty()) {
            return new ExportPart(NOT_APPLICABLE, Map.of(), null, List.of(), Instant.now());
        }
        return new ExportPart(DONE, data, null, warnings, Instant.now());
    }

    private List<Map<String, Object>> siClaims(List<UUID> employments, List<String> warnings) {
        UUID tenant = TenantContext.current().tenantId();
        List<Map<String, Object>> out = new ArrayList<>();
        for (SealedSiClaim c : store.siClaims(employments)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("leaveRequestId", c.requestId());
            try {
                m.put("certificateNo", open(tenant, c, "si_certificate_no_enc", c.certificateNo()));
                m.put("issuingFacility", open(tenant, c, "si_issuing_facility_enc", c.issuingFacility()));
                m.put("diagnosisCategory", open(tenant, c, "si_diagnosis_category_enc", c.diagnosisCategory()));
                m.put("childId", open(tenant, c, "child_id_enc", c.childId()));
            } catch (RuntimeException e) {
                warnings.add("leave request " + c.requestId() + ": SI claim data could not be read (key destroyed?)");
            }
            out.add(m);
        }
        return out;
    }

    private String open(UUID tenant, SealedSiClaim c, String column, byte[] sealed) {
        return sealed == null ? null : cipher.decrypt(tenant, c.personId(), column, sealed, c.keyVersion());
    }

    @Override
    @AttTransactional
    public Outcome erase(Request request) {
        UUID person = request.subjectId();
        List<Employment> employments = store.employmentsOfPerson(person);
        if (employments.isEmpty() && store.capturesOfPerson(person) == 0) {
            return new Outcome(NOT_APPLICABLE, null, null, List.of(), List.of(), null, Instant.now());
        }
        Optional<LocalDate[]> earlier = store.hold(request.requestId());
        CaptureDsrPart.Erased erased = captures.erase(person); // idempotent: a retry finds nothing left to purge
        LocalDate today = clock.today();
        boolean live = employments.stream().anyMatch(Employment::live);
        LocalDate lastEnd = employments.stream()
                .map(e -> e.terminationDate() != null ? e.terminationDate() : e.hireDate())
                .max(LocalDate::compareTo).orElse(null);
        LocalDate retainedUntil = null;
        String why = "Attendance records kept for labour inspection and social insurance (NFR-ATT-007, VN-20) "
                + "[verify-legal]";
        if (earlier.isPresent()) {
            retainedUntil = earlier.get()[0];
        } else if (live) {
            why += "; an employment is live: the retention runs from its end";
        } else if (lastEnd != null) {
            Optional<Integer> years = legal.find(LP_RETENTION_YEARS, LegalParameters.Scope.tenant(), today)
                    .map(LegalParameters.Value::asInt);
            if (years.isPresent()) {
                retainedUntil = lastEnd.plusYears(years.get());
            } else {
                why += "; legal parameter " + LP_RETENTION_YEARS + " missing: retention end unknown";
            }
        }
        if (earlier.isEmpty()) {
            store.insertHold(person, request.requestId(), request.requestRef(), retainedUntil, lastEnd,
                    CaptureDsrPart.CLEARED, RETAINED);
        }
        audit.record(new BusinessAction("DSR_ERASE", "att", "person", person, null,
                Map.of("request", String.valueOf(request.requestRef()), "captures", String.valueOf(erased.captures()),
                        "selfies", String.valueOf(erased.selfies()), "retainedUntil", String.valueOf(retainedUntil))));
        return new Outcome(RETAINED_LEGAL, "ATTENDANCE_RECORDS", retainedUntil, CaptureDsrPart.CLEARED, RETAINED, why,
                Instant.now());
    }
}
