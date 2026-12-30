package vn.yourhrm.attendance.internal.application.notify;

import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.NotificationTemplateCatalogue;
import vn.yourhrm.core.api.NotificationTemplateDefinition;
import vn.yourhrm.core.api.NotificationTemplateDefinition.Placeholder;
import vn.yourhrm.core.api.NotificationTemplateDefinition.Placeholder.Kind;

/**
 * Dev3 ta-p2-r3 (D-ta-r2-dev3-03): templates (in-app + e-mail, vi/en) of {@link ToilLeaverNotifications}. Kept apart
 * from the sender: Core's template registry is built before its notification service.
 */
@Component
public class ToilLeaverNotificationTemplates implements NotificationTemplateCatalogue {

    private static final Placeholder START = new Placeholder("startDate", Kind.DATE);
    private static final Placeholder END = new Placeholder("endDate", Kind.DATE);
    private static final Placeholder LWD = new Placeholder("lastWorkingDate", Kind.DATE);
    private static final Placeholder NEW_END = new Placeholder("newEndDate", Kind.DATE);

    @Override
    public String module() {
        return "att";
    }

    @Override
    public List<NotificationTemplateDefinition> templates() {
        List<NotificationTemplateDefinition> out = new ArrayList<>();
        // Dev3 ta-p2-r3 --------------------------------------------------------------------------------------------
        add(out, ToilLeaverNotifications.TOIL_LEAVE_WITHDRAWN, List.of(START, END, LWD),
                "Đơn nghỉ bù {{startDate}} - {{endDate}} đã được rút do bạn nghỉ việc",
                "Ngày làm việc cuối cùng của bạn là {{lastWorkingDate}}. Đơn nghỉ bù (TOIL) đang chờ duyệt từ "
                        + "{{startDate}} đến {{endDate}} nằm sau ngày này nên đã được hệ thống rút. Số giờ nghỉ bù còn "
                        + "lại được quyết toán theo chính sách khi nghỉ việc.",
                "Your time-off-in-lieu leave {{startDate}} - {{endDate}} was withdrawn",
                "Your last working day is {{lastWorkingDate}}. Your pending time-off-in-lieu leave from {{startDate}} "
                        + "to {{endDate}} lies after it and was withdrawn by the system. The TOIL left is settled per "
                        + "the termination policy.");
        add(out, ToilLeaverNotifications.TOIL_LEAVE_SHORTENED, List.of(START, END, LWD, NEW_END),
                "Đơn nghỉ bù {{startDate}} - {{endDate}} đã được rút ngắn do bạn nghỉ việc",
                "Ngày làm việc cuối cùng của bạn là {{lastWorkingDate}}. Đơn nghỉ bù (TOIL) đang chờ duyệt từ "
                        + "{{startDate}} đến {{endDate}} đã được rút phần sau ngày này: nay đơn kết thúc ngày "
                        + "{{newEndDate}} và vẫn chờ duyệt.",
                "Your time-off-in-lieu leave {{startDate}} - {{endDate}} was shortened",
                "Your last working day is {{lastWorkingDate}}. The part of your pending time-off-in-lieu leave "
                        + "{{startDate}} - {{endDate}} after it was withdrawn: the request now ends on {{newEndDate}} "
                        + "and is still awaiting approval.");
        add(out, ToilLeaverNotifications.TOIL_LEAVE_APPROVAL_BLOCKED, List.of(START, END, LWD),
                "Đơn nghỉ bù {{startDate}} - {{endDate}} không được áp dụng",
                "Đơn nghỉ bù (TOIL) từ {{startDate}} đến {{endDate}} được duyệt sau khi số giờ nghỉ bù của bạn đã "
                        + "được quyết toán khi nghỉ việc (ngày làm việc cuối cùng {{lastWorkingDate}}), nên không còn "
                        + "số dư để áp dụng. Đơn được chuyển sang Từ chối; liên hệ bộ phận nhân sự nếu cần.",
                "Your time-off-in-lieu leave {{startDate}} - {{endDate}} was not applied",
                "Your time-off-in-lieu leave from {{startDate}} to {{endDate}} was approved after your TOIL was "
                        + "settled on termination (last working day {{lastWorkingDate}}), so no balance is left for it. "
                        + "The request is now Rejected; contact HR if needed.");
        // end Dev3 ta-p2-r3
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
