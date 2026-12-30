package vn.yourhrm.people.internal.application.rechire;

import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.NotificationTemplateCatalogue;
import vn.yourhrm.core.api.NotificationTemplateDefinition;
import vn.yourhrm.core.api.NotificationTemplateDefinition.Placeholder;
import vn.yourhrm.core.api.NotificationTemplateDefinition.Placeholder.Kind;

/**
 * PPL-P2C-09: Recruitment amended or withdrew a hire after HR processed its hand-off. In-app + e-mail, VI and EN, to
 * the holders of {@code hr.employment.create} on the hand-off's legal entity. No personal data in the placeholders:
 * the change type (AMENDED / WITHDRAWN) and the start date; the candidate is behind the deep link.
 */
@Component
public class HireHandoffNotificationTemplates implements NotificationTemplateCatalogue {

    public static final String EVENT_NEEDS_REVIEW = "hr.HireHandoffNeedsReview";

    @Override
    public String module() {
        return "hr";
    }

    @Override
    public List<NotificationTemplateDefinition> templates() {
        List<Placeholder> p = List.of(new Placeholder("changeType", Kind.TEXT),
                new Placeholder("startDate", Kind.TEXT));
        String subjectVi = "Hồ sơ bàn giao tuyển dụng cần xem lại";
        String bodyVi = "Tuyển dụng đã thay đổi ({{changeType}}) một hồ sơ đã nhận việc, ngày vào làm {{startDate}}. "
                + "Hãy hủy tuyển, chấm dứt hoặc áp dụng thay đổi trong Nhân sự rồi đóng cờ xem lại kèm ghi chú.";
        String subjectEn = "Hire hand-off needs review";
        String bodyEn = "Recruitment changed ({{changeType}}) a hire already processed, start date {{startDate}}. "
                + "Cancel the hire, separate or apply the change in People, then close the review with a note.";
        List<NotificationTemplateDefinition> out = new ArrayList<>();
        out.add(new NotificationTemplateDefinition(EVENT_NEEDS_REVIEW, "WORKFLOW", false, "IN_APP", "vi-VN",
                subjectVi, bodyVi, "TEXT", p, false));
        out.add(new NotificationTemplateDefinition(EVENT_NEEDS_REVIEW, "WORKFLOW", false, "IN_APP", "en-US",
                subjectEn, bodyEn, "TEXT", p, false));
        out.add(new NotificationTemplateDefinition(EVENT_NEEDS_REVIEW, "WORKFLOW", false, "EMAIL", "vi-VN",
                subjectVi, bodyVi + " {{deepLink}}", "TEXT", p, false));
        out.add(new NotificationTemplateDefinition(EVENT_NEEDS_REVIEW, "WORKFLOW", false, "EMAIL", "en-US",
                subjectEn, bodyEn + " {{deepLink}}", "TEXT", p, false));
        return out;
    }
}
