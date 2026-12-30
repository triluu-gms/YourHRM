package vn.yourhrm.attendance.internal.application;

import static vn.yourhrm.shared.auth.api.PermissionAction.CREATE;
import static vn.yourhrm.shared.auth.api.PermissionAction.EXPORT;
import static vn.yourhrm.shared.auth.api.PermissionAction.IMPORT;
import static vn.yourhrm.shared.auth.api.PermissionAction.UPDATE;
import static vn.yourhrm.shared.auth.api.PermissionAction.VIEW;
import static vn.yourhrm.shared.auth.api.PermissionDefinition.of;

import java.util.List;
import org.springframework.stereotype.Component;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.shared.auth.api.PermissionCatalogue;
import vn.yourhrm.shared.auth.api.PermissionDefinition;

/** Time &amp; Attendance's permission catalogue, registered by Core into {@code core.permission}. */
@Component
class AttendancePermissionCatalogue implements PermissionCatalogue {

    @Override
    public String module() {
        return "att";
    }

    @Override
    public List<PermissionDefinition> permissions() {
        return List.of(
                of(AttendancePermissions.HOLIDAY_CALENDAR_VIEW, VIEW, "Xem lịch ngày lễ", "View holiday calendars"),
                of(AttendancePermissions.HOLIDAY_CALENDAR_UPDATE, UPDATE, "Cập nhật lịch ngày lễ",
                        "Change holiday calendars"),
                of(AttendancePermissions.SCHEDULE_CONFIG_VIEW, VIEW, "Xem ca và lịch làm việc",
                        "View shifts and schedule patterns"),
                of(AttendancePermissions.SCHEDULE_CONFIG_UPDATE, UPDATE, "Cấu hình ca và lịch làm việc",
                        "Configure shifts, schedule patterns and rules"),
                of(AttendancePermissions.SCHEDULE_ASSIGNMENT_VIEW, VIEW, "Xem phân lịch làm việc",
                        "View schedule assignments"),
                of(AttendancePermissions.SCHEDULE_ASSIGNMENT_UPDATE, UPDATE, "Phân lịch làm việc",
                        "Assign work schedules"),
                of(AttendancePermissions.SCHEDULE_ASSIGNMENT_IMPORT, IMPORT, "Import phân lịch làm việc hàng loạt",
                        "Import schedule assignments in bulk"),
                of(AttendancePermissions.DEVICE_VIEW, VIEW, "Xem máy chấm công và ánh xạ mã chấm công",
                        "View devices and enrolment mappings"),
                of(AttendancePermissions.DEVICE_UPDATE, UPDATE, "Cập nhật máy chấm công và ánh xạ mã chấm công",
                        "Change devices and enrolment mappings"),
                of(AttendancePermissions.PUNCH_VIEW, VIEW, "Xem dữ liệu chấm công thô", "View raw punches"),
                of(AttendancePermissions.PUNCH_IMPORT, IMPORT, "Import dữ liệu chấm công", "Import punch files"),
                of(AttendancePermissions.PUNCH_RESOLVE, UPDATE, "Xử lý lượt chấm bị cách ly",
                        "Resolve quarantined punches"),
                of(AttendancePermissions.PUNCH_VOID, UPDATE, "Hủy lô import dữ liệu chấm công",
                        "Void punch import batches").asPrivileged(),
                // Dev2 ta-p2: online time capture
                of(AttendancePermissions.DEVICE_INGEST, CREATE, "Đẩy lượt chấm từ connector máy chấm công / API",
                        "Push punches from device connectors / the API"),
                of(AttendancePermissions.GEOFENCE_VIEW, VIEW, "Xem vùng chấm công (geofence, Wi-Fi)",
                        "View check-in zones (geofence, Wi-Fi)"),
                of(AttendancePermissions.GEOFENCE_UPDATE, UPDATE, "Cấu hình vùng chấm công (geofence, Wi-Fi)",
                        "Configure check-in zones (geofence, Wi-Fi)"),
                of(AttendancePermissions.PUNCH_CHECKIN, CREATE, "Tự chấm công trên mobile / web",
                        "Check in / out on mobile / web"),
                of(AttendancePermissions.PUNCH_REVIEW, UPDATE, "Rà soát lượt chấm mobile / web cần xem xét",
                        "Review mobile / web punches held for review"),
                of(AttendancePermissions.CAPTURE_SENSITIVE_VIEW, VIEW, "Xem vị trí GPS và ảnh selfie khi chấm công",
                        "View GPS position and selfie of check-ins").asSensitive(),
                of(AttendancePermissions.TIMESHEET_VIEW, VIEW, "Xem bảng công ngày", "View daily timesheets"),
                of(AttendancePermissions.TIMESHEET_UPDATE, UPDATE, "Điều chỉnh và tính lại bảng công",
                        "Edit and recalculate timesheets"),
                of(AttendancePermissions.TIMESHEET_CORRECTION_REQUEST, CREATE, "Gửi yêu cầu điều chỉnh chấm công",
                        "Request attendance corrections"),
                of(AttendancePermissions.MENSTRUAL_BREAK_DECLARE, CREATE, "Khai báo ngày nghỉ hành kinh có hưởng lương",
                        "Declare menstrual paid break days"),
                of(AttendancePermissions.MENSTRUAL_BREAK_VIEW, VIEW, "Xem khai báo nghỉ hành kinh",
                        "View menstrual break declarations").asSensitive(),
                of(AttendancePermissions.ATTENDANCE_CODE_VIEW, VIEW, "Xem ký hiệu chấm công",
                        "View attendance codes"),
                of(AttendancePermissions.ATTENDANCE_CODE_UPDATE, UPDATE, "Cấu hình ký hiệu chấm công",
                        "Configure attendance codes"),
                of(AttendancePermissions.OVERTIME_VIEW, VIEW, "Xem làm thêm giờ", "View overtime"),
                of(AttendancePermissions.OVERTIME_REQUEST, CREATE, "Đăng ký làm thêm giờ", "Request overtime"),
                of(AttendancePermissions.OVERTIME_CONSENT, UPDATE, "Xác nhận đồng ý làm thêm giờ",
                        "Consent to overtime"),
                of(AttendancePermissions.OVERTIME_CAP_OVERRIDE, UPDATE, "Vượt giới hạn làm thêm giờ có lý do",
                        "Override overtime caps with a reason"),
                of(AttendancePermissions.LEAVE_TYPE_VIEW, VIEW, "Xem loại nghỉ và chính sách nghỉ",
                        "View leave types and policies"),
                of(AttendancePermissions.LEAVE_TYPE_UPDATE, UPDATE, "Cấu hình loại nghỉ và chính sách nghỉ",
                        "Configure leave types and policies"),
                of(AttendancePermissions.LEAVE_REQUEST_VIEW, VIEW, "Xem đơn nghỉ", "View leave requests"),
                of(AttendancePermissions.LEAVE_REQUEST_CREATE, CREATE, "Tạo và rút đơn nghỉ",
                        "Create and withdraw leave requests"),
                of(AttendancePermissions.LEAVE_REQUEST_MANAGE, UPDATE, "Xử lý đơn nghỉ đã duyệt",
                        "Handle approved leave requests"),
                of(AttendancePermissions.LEAVE_REQUEST_VIEW_ATTACHMENT, VIEW, "Xem tệp đính kèm của đơn nghỉ",
                        "View the attachments of leave requests"),
                of(AttendancePermissions.LEAVE_SI_DATA_VIEW, VIEW, "Xem dữ liệu hồ sơ BHXH của đơn nghỉ",
                        "View SI claim data of leave requests"),
                of(AttendancePermissions.LEAVE_BALANCE_VIEW, VIEW, "Xem số dư phép", "View leave balances"),
                of(AttendancePermissions.LEAVE_BALANCE_ADJUST, UPDATE, "Điều chỉnh và tính số dư phép",
                        "Adjust and run leave balances"),
                of(AttendancePermissions.LEAVE_BALANCE_IMPORT, IMPORT, "Import số dư phép đầu kỳ",
                        "Import opening leave balances"),
                of(AttendancePermissions.PERIOD_VIEW, VIEW, "Xem kỳ chấm công và kết quả chấm công",
                        "View attendance periods and results"),
                of(AttendancePermissions.PERIOD_CLOSE, UPDATE, "Chốt kỳ chấm công", "Close attendance periods"),
                of(AttendancePermissions.PERIOD_REOPEN, UPDATE, "Mở lại kỳ chấm công đã chốt",
                        "Reopen closed attendance periods"),
                of(AttendancePermissions.PERIOD_HOLD, VIEW, "Nhận yêu cầu giải phóng kỳ chấm công đang giữ",
                        "Receive release requests of held periods"),
                of(AttendancePermissions.OVERTIME_IMPORT, IMPORT, "Import số giờ làm thêm lũy kế đầu kỳ",
                        "Import year-to-date overtime"),
                of(AttendancePermissions.ESS_VIEW, VIEW, "Xem chấm công của tôi", "View my attendance"),
                of(AttendancePermissions.REMINDER_RUN, UPDATE, "Chạy nhắc việc chấm công",
                        "Run attendance reminders"),
                of(AttendancePermissions.INTEGRATION_VIEW, VIEW, "Xem sự kiện tích hợp chấm công",
                        "View T&A integration inbox"),
                of(AttendancePermissions.INTEGRATION_RESYNC, UPDATE, "Đồng bộ lại dữ liệu tích hợp chấm công",
                        "Re-sync T&A integration data"),
                of(AttendancePermissions.TIMESHEET_IMPORT, IMPORT, "Import bảng công ngày", "Import daily timesheets"),
                of(AttendancePermissions.RESULT_IMPORT, IMPORT, "Import kết quả chấm công kỳ",
                        "Import the attendance result"),
                of(AttendancePermissions.JOB_RUN, UPDATE, "Chạy job đêm của chấm công", "Run the T&A nightly job"),
                of(AttendancePermissions.REPORT_EXPORT, EXPORT, "Xuất báo cáo chấm công ra Excel",
                        "Export T&A reports to Excel"),
                // Dev1 ta-p2
                of(AttendancePermissions.DAY_SWAP_VIEW, VIEW, "Xem hoán đổi ngày làm việc", "View day swaps"),
                of(AttendancePermissions.DAY_SWAP_UPDATE, UPDATE, "Cập nhật hoán đổi ngày làm việc và ngày làm bù",
                        "Change day swaps and make-up days"),
                of(AttendancePermissions.ROSTER_VIEW, VIEW, "Xem phân ca", "View rosters"),
                of(AttendancePermissions.ROSTER_UPDATE, UPDATE, "Lập và chỉnh sửa phân ca", "Plan and edit rosters"),
                of(AttendancePermissions.ROSTER_PUBLISH, UPDATE, "Công bố phân ca", "Publish rosters"),
                of(AttendancePermissions.ROSTER_OVERRIDE, UPDATE, "Công bố phân ca vi phạm kiểm tra hợp lệ có lý do",
                        "Publish rosters with validation findings, with a reason").asPrivileged(),
                of(AttendancePermissions.SHIFT_SWAP_REQUEST, CREATE, "Yêu cầu và trả lời đổi ca",
                        "Request and answer shift swaps"),
                of(AttendancePermissions.SHIFT_SWAP_VIEW, VIEW, "Xem yêu cầu đổi ca", "View shift swap requests"),
                // Dev3 ta-p2
                of(AttendancePermissions.POLICY_VIEW, VIEW, "Xem bộ chính sách chấm công", "View T&A policy sets"),
                of(AttendancePermissions.POLICY_UPDATE, UPDATE, "Cấu hình và gán bộ chính sách chấm công",
                        "Configure and assign T&A policy sets"),
                of(AttendancePermissions.TOIL_VIEW, VIEW, "Xem số dư nghỉ bù", "View TOIL balances"),
                of(AttendancePermissions.TOIL_MANAGE, UPDATE, "Điều chỉnh số dư nghỉ bù, chạy hết hạn nghỉ bù",
                        "Adjust TOIL balances and run TOIL expiry"),
                // end Dev3 ta-p2
                // Dev4 ta-p2
                of(AttendancePermissions.TRIP_VIEW, VIEW, "Xem đơn công tác và làm việc tại nhà",
                        "View business trips and WFH requests"),
                of(AttendancePermissions.TRIP_REQUEST, CREATE, "Đăng ký công tác và làm việc tại nhà",
                        "Request business trips and WFH"),
                of(AttendancePermissions.TRIP_MANAGE, UPDATE, "Hủy công tác / làm việc tại nhà đã duyệt",
                        "Cancel approved business trips and WFH"),
                of(AttendancePermissions.TEAM_CALENDAR_VIEW, VIEW, "Xem lịch nghỉ của nhóm", "View the team calendar"),
                of(AttendancePermissions.TEAM_CALENDAR_CONFIG, UPDATE, "Cấu hình định biên tối thiểu theo đơn vị",
                        "Configure minimum staffing per unit"),
                of(AttendancePermissions.MSS_VIEW, VIEW, "Xem bảng điều khiển chấm công của quản lý",
                        "View the manager attendance dashboard"),
                of(AttendancePermissions.TIMESHEET_CONFIRM, CREATE, "Xác nhận bảng công tháng của tôi",
                        "Confirm my monthly timesheet"),
                of(AttendancePermissions.TIMESHEET_SIGNOFF, UPDATE, "Ký duyệt bảng công của đơn vị",
                        "Sign off unit timesheets"),
                of(AttendancePermissions.ESCALATION_RUN, UPDATE, "Chạy leo thang yêu cầu chờ duyệt trước chốt kỳ",
                        "Run escalation of pending requests before close"),
                // end Dev4 ta-p2
                // Dev4 ta-p2-r3
                of(AttendancePermissions.TIMESHEET_DISPUTE_CLOSE, UPDATE, "Đóng khiếu nại bảng công chỉ có bình luận",
                        "Close comment-only timesheet disputes"));
                // end Dev4 ta-p2-r3
    }
}
