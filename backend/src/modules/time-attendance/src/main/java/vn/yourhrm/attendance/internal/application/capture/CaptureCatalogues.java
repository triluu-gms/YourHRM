package vn.yourhrm.attendance.internal.application.capture;

import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;
import vn.yourhrm.attendance.internal.domain.capture.CheckInRules;
import vn.yourhrm.core.api.SettingCatalogue;
import vn.yourhrm.core.api.SettingDefinition;
import vn.yourhrm.shared.common.privacy.ConsentChecks;
import vn.yourhrm.shared.common.privacy.PersonalDataCatalogue;

/**
 * What online time capture registers (Dev2 ta-p2): the policy settings per legal entity (Core settings, effective
 * dated like the other T&amp;A policies) and the personal data it keeps with its consent purposes (SaaS inventory,
 * BR-SAAS-079/080; NFR-ATT-008).
 */
@Component
public class CaptureCatalogues implements SettingCatalogue, PersonalDataCatalogue {

    /** BR-ATT-026: punches of one employee within this many seconds are merged (0 = never). */
    public static final String MERGE_WINDOW_SECONDS = "att.punch_merge_window_seconds";
    /** BR-ATT-026: device clock drift above this many minutes raises an alert. */
    public static final String CLOCK_DRIFT_MINUTES = "att.device_clock_drift_minutes";
    /** NFR-ATT-004: oldest punch (days back) a connector may still deliver from its offline buffer (≥ 7). */
    public static final String MAX_BACKFILL_DAYS = "att.connector_max_backfill_days";
    /** BR-ATT-023: mobile check-in allowed. */
    public static final String MOBILE_ENABLED = "att.mobile_checkin_enabled";
    /** BR-ATT-024: web (ESS) check-in allowed. */
    public static final String WEB_ENABLED = "att.web_checkin_enabled";
    /** BR-ATT-024: employee categories allowed to check in on the web; empty = every category. */
    public static final String WEB_GROUPS = "att.web_checkin_employee_categories";
    /** BR-ATT-024: IP ranges (CIDR) of web check-in; empty = any address. */
    public static final String WEB_IP_RANGES = "att.web_checkin_ip_ranges";
    /** BR-ATT-023: which location check a mobile check-in needs. */
    public static final String ZONE_MODE = "att.checkin_zone_mode";
    /** BR-ATT-023: a check-in outside the zone (or IP range) is held for REVIEW or REJECTED. */
    public static final String OUTSIDE_ACTION = "att.checkin_outside_action";
    /** NFR-ATT-009: a spoofed location / rooted device is held for REVIEW or REJECTED. */
    public static final String SPOOF_ACTION = "att.checkin_spoof_action";
    /** BR-ATT-023: a selfie is required on mobile. */
    public static final String SELFIE_REQUIRED = "att.checkin_selfie_required";
    /** BR-ATT-023: the client's liveness check must pass (else REVIEW). */
    public static final String LIVENESS_REQUIRED = "att.checkin_liveness_required";
    /** GPS accuracy (metres) above which a check-in is held for review. */
    public static final String MAX_ACCURACY_M = "att.checkin_max_accuracy_m";
    /** Hours an offline mobile check-in may wait in the app before it is refused. */
    public static final String OFFLINE_MAX_HOURS = "att.checkin_offline_max_hours";
    /** NFR-ATT-008: days the selfie, GPS position and IP of a check-in are kept (default 90). */
    public static final String RETENTION_DAYS = "att.checkin_sensitive_retention_days";

    // Dev2 ta-p2-r2 (D-ta-int-04)
    /** An approved WFH day needs a web / mobile check-in, else the day is an exception (default off). */
    public static final String WFH_CHECKIN_REQUIRED = "att.wfh_checkin_required";
    // end Dev2 ta-p2-r2

    /** Consent purpose of storing the GPS position of a check-in (NFR-ATT-008). */
    public static final String CONSENT_LOCATION = "att.checkin_location";
    /** Consent purpose of storing a check-in selfie (NFR-ATT-008). */
    public static final String CONSENT_SELFIE = "att.checkin_selfie";

    private static final Set<String> LE = Set.of("TENANT", "LEGAL_ENTITY");
    private static final Set<String> LE_LOC = Set.of("TENANT", "LEGAL_ENTITY", "LOCATION");

    @Override
    public String module() {
        return "att";
    }

    @Override
    public List<SettingDefinition> settings() {
        List<String> actions = List.of("REVIEW", "REJECT");
        return List.of(
                new SettingDefinition(MERGE_WINDOW_SECONDS, "INT", List.of(), 60, LE, true, false,
                        "Gộp các lượt chấm của cùng nhân viên trong khoảng (giây, 0 = không gộp)",
                        "Merge punches of the same employee within (seconds, 0 = never)"),
                new SettingDefinition(CLOCK_DRIFT_MINUTES, "INT", List.of(), 5, LE, true, false,
                        "Cảnh báo khi đồng hồ máy chấm công lệch quá (phút)",
                        "Alert when a device clock drifts by more than (minutes)"),
                new SettingDefinition(MAX_BACKFILL_DAYS, "INT", List.of(), 35, LE, true, false,
                        "Số ngày tối đa connector được gửi bù lượt chấm từ bộ đệm offline (tối thiểu 7)",
                        "Days back a connector may deliver buffered punches (at least 7)"),
                new SettingDefinition(MOBILE_ENABLED, "BOOL", List.of(), false, LE, true, false,
                        "Cho phép chấm công trên ứng dụng di động", "Allow check-in on the mobile app"),
                new SettingDefinition(WEB_ENABLED, "BOOL", List.of(), false, LE, true, false,
                        "Cho phép chấm công trên web ESS", "Allow check-in on the ESS web"),
                new SettingDefinition(WEB_GROUPS, "JSON", List.of(), List.of(), LE, true, false,
                        "Nhóm nhân viên (mã loại nhân viên) được chấm công trên web; rỗng = tất cả",
                        "Employee categories allowed to check in on the web; empty = all"),
                new SettingDefinition(WEB_IP_RANGES, "JSON", List.of(), List.of(), LE_LOC, true, false,
                        "Dải IP (CIDR) được chấm công trên web; rỗng = mọi địa chỉ",
                        "IP ranges (CIDR) allowed for web check-in; empty = any address"),
                new SettingDefinition(ZONE_MODE, "ENUM",
                        java.util.Arrays.stream(CheckInRules.ZoneMode.values()).map(Enum::name).toList(),
                        CheckInRules.ZoneMode.GEOFENCE_OR_WIFI.name(), LE_LOC, true, false,
                        "Kiểm tra vị trí khi chấm công mobile: geofence, Wi-Fi, một trong hai, cả hai, không kiểm tra",
                        "Location check of mobile check-in: geofence, Wi-Fi, either, both, none"),
                new SettingDefinition(OUTSIDE_ACTION, "ENUM", actions, "REVIEW", LE_LOC, true, false,
                        "Lượt chấm ngoài vùng / ngoài dải IP: cần rà soát hoặc từ chối",
                        "Check-in outside the zone / IP range: hold for review or reject"),
                new SettingDefinition(SPOOF_ACTION, "ENUM", actions, "REVIEW", LE, true, false,
                        "Phát hiện vị trí giả / thiết bị root: cần rà soát hoặc từ chối",
                        "Spoofed location / rooted device: hold for review or reject"),
                new SettingDefinition(SELFIE_REQUIRED, "BOOL", List.of(), false, LE_LOC, true, false,
                        "Bắt buộc chụp selfie khi chấm công mobile", "Selfie required on mobile check-in"),
                new SettingDefinition(LIVENESS_REQUIRED, "BOOL", List.of(), false, LE_LOC, true, false,
                        "Bắt buộc kiểm tra người thật (liveness) với selfie", "Liveness check required with the selfie"),
                new SettingDefinition(MAX_ACCURACY_M, "INT", List.of(), 100, LE_LOC, true, false,
                        "Độ chính xác GPS tối đa (mét); kém hơn thì cần rà soát",
                        "Maximum GPS accuracy (metres); worse is held for review"),
                new SettingDefinition(OFFLINE_MAX_HOURS, "INT", List.of(), 72, LE, true, false,
                        "Số giờ tối đa một lượt chấm offline trên điện thoại được gửi muộn",
                        "Hours an offline mobile check-in may be sent late"),
                new SettingDefinition(RETENTION_DAYS, "INT", List.of(), 90, LE, true, false,
                        "Số ngày lưu ảnh selfie, vị trí GPS và IP của lượt chấm (NĐ13/PDPL)",
                        "Days the selfie, GPS position and IP of a check-in are kept (PDPL)"),
                // Dev2 ta-p2-r2 (D-ta-int-04)
                new SettingDefinition(WFH_CHECKIN_REQUIRED, "BOOL", List.of(), false, LE, true, false,
                        "Ngày làm việc tại nhà (WFH) bắt buộc chấm công trên web / mobile; thiếu lượt chấm thì "
                                + "ngày đó là ngoại lệ",
                        "Work-from-home days require a web / mobile check-in; without one the day is an exception")
                // end Dev2 ta-p2-r2
                );
    }

    // ------------------------------------------------------------------------------------- personal data (SaaS)

    @Override
    public List<Category> categories() {
        return List.of(
                new Category("CHECKIN_LOCATION", "att", "Vị trí GPS và IP khi chấm công", "Check-in GPS position and IP",
                        SENSITIVE, "P3", CONSENT, "Xác minh nhân viên chấm công tại nơi làm việc (BR-ATT-023/024)",
                        "Verify the employee checks in at the workplace (BR-ATT-023/024)",
                        List.of("att.punch_capture.geo_enc", "att.punch_capture.ip_enc",
                                "att.punch_capture.distance_m"),
                        null, CONSENT_LOCATION),
                new Category("CHECKIN_SELFIE", "att", "Ảnh selfie khi chấm công", "Check-in selfie", SENSITIVE, "P3",
                        CONSENT, "Xác minh người chấm công là chính nhân viên (BR-ATT-023); không lưu mẫu sinh trắc học",
                        "Verify the person checking in is the employee (BR-ATT-023); no biometric template is kept",
                        List.of("att.punch_selfie.photo_enc"), null, CONSENT_SELFIE),
                new Category("PUNCH_PRESENCE", "att", "Thời điểm chấm công", "Punch times", BASIC, "P2", CONTRACT,
                        "Tính công theo hợp đồng lao động", "Attendance under the labour contract",
                        List.of("att.raw_punch.punch_at", "att.punch_capture.captured_at"), null, null),
                // Dev2 ta-p2-r2 (D-ta-int-06): the rest of what the one att DSR handler exports
                new Category("ATTENDANCE_RECORDS", "att", "Bảng công, phép, làm thêm giờ, công tác / WFH",
                        "Timesheets, leave, overtime, trips / WFH", BASIC, "P2", LEGAL_OBLIGATION,
                        "Tính công, phép và làm thêm giờ; lưu hồ sơ phục vụ thanh tra lao động (BLLĐ, NFR-ATT-007)",
                        "Attendance, leave and overtime; records kept for labour inspection (NFR-ATT-007)",
                        List.of("att.daily_timesheet", "att.timesheet_correction", "att.leave_request",
                                "att.leave_balance_ledger", "att.overtime_request", "att.overtime_result",
                                "att.toil_ledger", "att.business_trip", "att.remote_work_request",
                                // P2C Dev7: the rest of what the DSR handler exports (AttendanceDsrCoverage)
                                "att.attendance_result_line", "att.change_request", "att.retro_request",
                                "att.ot_cap_ledger", "att.ot_detection", "att.roster_line", "att.shift_swap_request",
                                "att.schedule_assignment", "att.enrolment_mapping.enrol_id"),
                        null, null),
                // P2C Dev7: a declared day reveals health information (table comment pii:P2 sensitive-derived)
                new Category("MENSTRUAL_BREAK", "att", "Ngày đăng ký nghỉ giữa giờ trong kỳ kinh nguyệt",
                        "Declared menstrual-break days", SENSITIVE, "P2", LEGAL_OBLIGATION,
                        "Bảo đảm quyền nghỉ của lao động nữ (BLLĐ 2019 Đ.137) [verify-legal]",
                        "Female employees' statutory break (Labour Code 2019 art. 137) [verify-legal]",
                        List.of("att.menstrual_break_day.work_date", "att.menstrual_break_day.employment_id"),
                        null, null),
                new Category("LEAVE_SI_CLAIM", "att", "Dữ liệu hồ sơ BHXH của đơn nghỉ (ốm, thai sản)",
                        "SI claim data of leave (sickness, maternity)", SENSITIVE, "P3", LEGAL_OBLIGATION,
                        "Hồ sơ hưởng chế độ BHXH (Luật BHXH 2024)", "Social-insurance benefit claims (SI Law 2024)",
                        List.of("att.leave_request.si_certificate_no_enc", "att.leave_request.si_issuing_facility_enc",
                                "att.leave_request.si_diagnosis_category_enc", "att.leave_request.child_id_enc"),
                        null, null)
                // end Dev2 ta-p2-r2
                );
    }

    @Override
    public List<ConsentPurpose> consentPurposes() {
        return List.of(
                new ConsentPurpose(CONSENT_LOCATION, "att", ConsentChecks.PERSON,
                        "Lưu vị trí GPS khi chấm công trên di động", "Keep the GPS position of mobile check-ins"),
                new ConsentPurpose(CONSENT_SELFIE, "att", ConsentChecks.PERSON,
                        "Lưu ảnh selfie khi chấm công trên di động", "Keep the selfie of mobile check-ins"));
    }
}
