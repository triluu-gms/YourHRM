package vn.yourhrm.attendance.internal.application.privacy;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What T&amp;A's data-subject-request handler ({@code AttendanceDsrHandler}) does with every table of {@code att} that
 * keeps data on a person (BR-SAAS-081, P2C Dev7). A table is "personal" when it has a subject key column (person or
 * employment) or a column / table classified {@code pii:P2} / {@code pii:P3}; the schema-driven test
 * {@code AttendanceDsrCoverageIT} fails when such a table is missing here. Actor references ({@code *_by}) are user
 * ids, anonymised by Core's erasure, not subject keys.
 */
public final class AttendanceDsrCoverage {

    public static final String EXPORTED = "EXPORTED";
    public static final String NOT_EXPORTED = "NOT_EXPORTED";

    /** Consent-based values purged at once. */
    public static final String ERASED = "ERASED";
    /** Attendance record kept for labour inspection / SI until the statutory end (latest employment end + years). */
    public static final String RETAINED_LEGAL = "RETAINED_LEGAL";
    /** Copy of another module's data kept in step by its events: the owner module exports and erases it. */
    public static final String PROJECTION = "PROJECTION";
    /** Evidence of the DSR itself. */
    public static final String DSR_EVIDENCE = "DSR_EVIDENCE";

    public record Treatment(String export, String erasure, String note) {
    }

    public static final Map<String, Treatment> TABLES;

    static {
        Map<String, Treatment> m = new LinkedHashMap<>();
        String inspection = "attendance record kept for labour inspection / SI (NFR-ATT-007, VN-20) [verify-legal]";
        for (String t : List.of("att.raw_punch", "att.daily_timesheet", "att.timesheet_correction",
                "att.timesheet_confirmation", "att.leave_request", "att.leave_cancellation", "att.leave_balance_ledger",
                "att.overtime_request", "att.overtime_result", "att.toil_ledger", "att.business_trip",
                "att.remote_work_request", "att.menstrual_break_day", "att.attendance_result",
                "att.attendance_result_line", "att.attendance_result_hold", "att.attendance_result_import_line",
                "att.change_request", "att.retro_request", "att.ot_cap_ledger", "att.ot_detection",
                "att.escalation_log", "att.timesheet_confirm_notice", "att.schedule_assignment", "att.roster_line",
                "att.shift_swap_request", "att.policy_assignment", "att.enrolment_mapping")) {
            m.put(t, new Treatment(EXPORTED, RETAINED_LEGAL, inspection));
        }
        m.put("att.leave_request", new Treatment(EXPORTED, RETAINED_LEGAL,
                "leave incl. SI sick-leave / maternity claim data (P3 decrypted in the package): SI benefit claim"
                        + " evidence (SI Law 2024) [verify-legal]"));
        m.put("att.menstrual_break_day", new Treatment(EXPORTED, RETAINED_LEGAL,
                "declared menstrual-break days (no detail): entitlement evidence (Labour Code art. 137) [verify-legal]"));
        m.put("att.punch_capture", new Treatment(EXPORTED, ERASED,
                "online check-ins: GPS / IP (consent) purged at once; time, outcome and review kept as punch evidence"));
        m.put("att.punch_selfie", new Treatment(EXPORTED, ERASED,
                "check-in selfies (consent): photo purged at once, metadata exported"));
        m.put("att.ext_hr_employment", new Treatment(EXPORTED, PROJECTION,
                "People's employment as T&A knows it (dates, status): exported, kept in step by people events"));
        for (String t : List.of("att.ext_hr_person", "att.ext_hr_assignment", "att.ext_hr_contract_suspension",
                "att.ext_hr_special_status", "att.ext_hr_employment_classification",
                "att.ext_pay_pay_group_assignment")) {
            m.put(t, new Treatment(NOT_EXPORTED, PROJECTION,
                    "projection of the owner module's record (exported and erased by hr / pay), kept in step by its"
                            + " events"));
        }
        m.put("att.dsr_retention_hold", new Treatment(NOT_EXPORTED, DSR_EVIDENCE,
                "the legal hold recorded by an erasure request (what was cleared / kept, until when)"));
        TABLES = Collections.unmodifiableMap(m);
    }

    /** Tables kept on erasure until the statutory end. */
    public static List<String> retained() {
        return TABLES.entrySet().stream().filter(e -> RETAINED_LEGAL.equals(e.getValue().erasure()))
                .map(Map.Entry::getKey).toList();
    }

    private AttendanceDsrCoverage() {
    }
}
