package vn.yourhrm.attendance.internal.application.notify;

import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.NotificationTemplateCatalogue;
import vn.yourhrm.core.api.NotificationTemplateDefinition;
import vn.yourhrm.core.api.NotificationTemplateDefinition.Placeholder;
import vn.yourhrm.core.api.NotificationTemplateDefinition.Placeholder.Kind;

/**
 * Dev4 ta-p2-r2: templates (in-app + e-mail, vi/en) of {@link Dev4R2Notifications}. Kept apart from the sender: Core's
 * template registry is built before its notification service, so a catalogue must not depend on the latter.
 */
@Component
public class Dev4R2NotificationTemplates implements NotificationTemplateCatalogue {

    private static final Placeholder EMPLOYEE_NO = new Placeholder("employeeNo", Kind.TEXT);
    private static final Placeholder START = new Placeholder("startDate", Kind.DATE);
    private static final Placeholder END = new Placeholder("endDate", Kind.DATE);
    private static final Placeholder NEW_END = new Placeholder("newEndDate", Kind.DATE);
    private static final Placeholder P_START = new Placeholder("periodStart", Kind.DATE);
    private static final Placeholder P_END = new Placeholder("periodEnd", Kind.DATE);
    private static final Placeholder WINDOW_TO = new Placeholder("windowTo", Kind.TEXT);

    @Override
    public String module() {
        return "att";
    }

    @Override
    public List<NotificationTemplateDefinition> templates() {
        List<NotificationTemplateDefinition> out = new ArrayList<>();
        // Dev4 ta-p2-r2 --------------------------------------------------------------------------------------------
        add(out, Dev4R2Notifications.LEAVE_CANCELLED_BY_EMPLOYEE, List.of(EMPLOYEE_NO, START, END),
                "Nhân viên {{employeeNo}} đã hủy đơn nghỉ {{startDate}} - {{endDate}}",
                "Nhân viên {{employeeNo}} đã tự hủy đơn nghỉ đã duyệt từ {{startDate}} đến {{endDate}}. Các ngày này "
                        + "nhân viên sẽ đi làm; vui lòng sắp xếp lại nhân lực nếu cần.",
                "Employee {{employeeNo}} cancelled the leave {{startDate}} - {{endDate}}",
                "Employee {{employeeNo}} cancelled their approved leave from {{startDate}} to {{endDate}}. They will "
                        + "work on these days; please re-plan the team if needed.");
        add(out, Dev4R2Notifications.LEAVE_SHORTENED_BY_EMPLOYEE, List.of(EMPLOYEE_NO, START, END, NEW_END),
                "Nhân viên {{employeeNo}} đã rút ngắn đơn nghỉ {{startDate}} - {{endDate}}",
                "Nhân viên {{employeeNo}} đã tự rút ngắn đơn nghỉ đã duyệt từ {{startDate}} - {{endDate}}: nay nghỉ "
                        + "đến hết ngày {{newEndDate}} và đi làm lại sau đó.",
                "Employee {{employeeNo}} shortened the leave {{startDate}} - {{endDate}}",
                "Employee {{employeeNo}} shortened their approved leave {{startDate}} - {{endDate}}: it now ends on "
                        + "{{newEndDate}} and they are back at work after that.");
        add(out, Dev4R2Notifications.LEAVE_CANCELLED_BY_HR, List.of(START, END),
                "Đơn nghỉ {{startDate}} - {{endDate}} của bạn đã bị hủy",
                "Bộ phận nhân sự đã hủy đơn nghỉ đã duyệt của bạn từ {{startDate}} đến {{endDate}}. Xem lý do và số "
                        + "ngày phép được hoàn trong mục Đơn nghỉ của tôi.",
                "Your leave {{startDate}} - {{endDate}} was cancelled",
                "HR cancelled your approved leave from {{startDate}} to {{endDate}}. See the reason and the days "
                        + "given back in My leave requests.");
        add(out, Dev4R2Notifications.LEAVE_SHORTENED_BY_HR, List.of(START, END, NEW_END),
                "Đơn nghỉ {{startDate}} - {{endDate}} của bạn đã được rút ngắn",
                "Bộ phận nhân sự đã rút ngắn đơn nghỉ đã duyệt của bạn từ {{startDate}} - {{endDate}}: nay nghỉ đến "
                        + "hết ngày {{newEndDate}}. Xem lý do trong mục Đơn nghỉ của tôi.",
                "Your leave {{startDate}} - {{endDate}} was shortened",
                "HR shortened your approved leave {{startDate}} - {{endDate}}: it now ends on {{newEndDate}}. See "
                        + "the reason in My leave requests.");
        add(out, Dev4R2Notifications.CONFIRM_WINDOW_OPEN, List.of(P_START, P_END, WINDOW_TO),
                "Mời xác nhận bảng công kỳ {{periodStart}} - {{periodEnd}}",
                "Bảng công kỳ {{periodStart}} - {{periodEnd}} của bạn đã sẵn sàng. Vui lòng xác nhận hoặc khiếu nại "
                        + "trong mục Xác nhận bảng công (hạn: {{windowTo}}).",
                "Please confirm your timesheet {{periodStart}} - {{periodEnd}}",
                "Your timesheet of {{periodStart}} - {{periodEnd}} is ready. Please confirm or dispute it in Timesheet "
                        + "confirmation (by: {{windowTo}}).");
        add(out, Dev4R2Notifications.RECONFIRM_REQUIRED, List.of(P_START, P_END),
                "Bảng công kỳ {{periodStart}} - {{periodEnd}} đã thay đổi, cần xác nhận lại",
                "Bảng công kỳ {{periodStart}} - {{periodEnd}} mà bạn đã xác nhận vừa được tính lại và số công/số giờ "
                        + "đã thay đổi. Vui lòng xem và xác nhận lại trong mục Xác nhận bảng công.",
                "Your timesheet {{periodStart}} - {{periodEnd}} changed: please confirm again",
                "The timesheet of {{periodStart}} - {{periodEnd}} you confirmed was recalculated and its days / hours "
                        + "changed. Please review and confirm it again in Timesheet confirmation.");
        add(out, Dev4R2Notifications.SIGNOFF_REVOKED, List.of(P_START, P_END),
                "Chữ ký bảng công kỳ {{periodStart}} - {{periodEnd}} đã bị thu hồi",
                "Bảng công của đơn vị bạn đã ký cho kỳ {{periodStart}} - {{periodEnd}} vừa được tính lại và số liệu "
                        + "đã thay đổi, nên chữ ký được thu hồi tự động. Vui lòng xem lại và ký lại.",
                "Your timesheet sign-off {{periodStart}} - {{periodEnd}} was revoked",
                "The timesheets of the unit you signed off for {{periodStart}} - {{periodEnd}} were recalculated and "
                        + "the figures changed, so the sign-off was revoked automatically. Please review and sign again.");
        // end Dev4 ta-p2-r2
        // Dev4 ta-p2-r3 --------------------------------------------------------------------------------------------
        add(out, Dev4R2Notifications.DISPUTE_SETTLED_RECONFIRM, List.of(P_START, P_END),
                "Khiếu nại bảng công kỳ {{periodStart}} - {{periodEnd}} đã được xử lý, cần xác nhận lại",
                "Các yêu cầu điều chỉnh trong khiếu nại bảng công kỳ {{periodStart}} - {{periodEnd}} của bạn đã được "
                        + "xử lý và bảng công đã thay đổi. Vui lòng xem và xác nhận lại trong mục Xác nhận bảng công.",
                "Your timesheet dispute {{periodStart}} - {{periodEnd}} was handled: please confirm again",
                "The correction requests of your timesheet dispute for {{periodStart}} - {{periodEnd}} were decided "
                        + "and the timesheet changed. Please review and confirm it again in Timesheet confirmation.");
        add(out, Dev4R2Notifications.DISPUTE_CLOSED, List.of(P_START, P_END),
                "Khiếu nại bảng công kỳ {{periodStart}} - {{periodEnd}} đã được đóng",
                "Bộ phận nhân sự đã xem và đóng khiếu nại bảng công kỳ {{periodStart}} - {{periodEnd}} của bạn. Xem "
                        + "lý do trong mục Xác nhận bảng công.",
                "Your timesheet dispute {{periodStart}} - {{periodEnd}} was closed",
                "HR reviewed and closed your timesheet dispute for {{periodStart}} - {{periodEnd}}. See the reason in "
                        + "Timesheet confirmation.");
        // end Dev4 ta-p2-r3
        return out;
    }

    private static void add(List<NotificationTemplateDefinition> out, String code, List<Placeholder> ph,
            String subjectVi, String bodyVi, String subjectEn, String bodyEn) {
        out.add(new NotificationTemplateDefinition(code, "WORKFLOW", false, "IN_APP", "vi-VN", subjectVi, bodyVi,
                "TEXT", ph, false));
        out.add(new NotificationTemplateDefinition(code, "WORKFLOW", false, "IN_APP", "en-US", subjectEn, bodyEn,
                "TEXT", ph, false));
        out.add(new NotificationTemplateDefinition(code, "WORKFLOW", false, "EMAIL", "vi-VN", subjectVi,
                bodyVi + " {{deepLink}}", "TEXT", ph, false));
        out.add(new NotificationTemplateDefinition(code, "WORKFLOW", false, "EMAIL", "en-US", subjectEn,
                bodyEn + " {{deepLink}}", "TEXT", ph, false));
    }

}
