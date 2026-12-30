package vn.yourhrm.people.internal.application.appraisal;

import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.NotificationTemplateCatalogue;
import vn.yourhrm.core.api.NotificationTemplateDefinition;
import vn.yourhrm.core.api.NotificationTemplateDefinition.Placeholder;
import vn.yourhrm.core.api.NotificationTemplateDefinition.Placeholder.Kind;

/**
 * Alerts of the appraisal stream (PPL-P2C-06/08): goals reopened, peer review requested. In-app + e-mail, VI and EN.
 * Placeholders are the cycle code only: no name, no score (BR-CORE-074); the record is behind the deep link.
 */
@Component
public class AppraisalNotificationTemplates implements NotificationTemplateCatalogue {

    public static final String GOALS_REOPENED = "hr.AppraisalGoalsReopened";
    public static final String PEER_REVIEW_REQUESTED = "hr.PeerReviewRequested";

    private static final Placeholder CYCLE_CODE = new Placeholder("cycleCode", Kind.TEXT);

    @Override
    public String module() {
        return "hr";
    }

    @Override
    public List<NotificationTemplateDefinition> templates() {
        List<NotificationTemplateDefinition> out = new ArrayList<>();
        add(out, GOALS_REOPENED,
                "Mục tiêu đánh giá {{cycleCode}} được mở lại",
                "Mục tiêu đánh giá kỳ {{cycleCode}} đã được mở lại để điều chỉnh. Vui lòng xem lý do, sửa và gửi lại mục tiêu.",
                "Appraisal goals {{cycleCode}} reopened",
                "The appraisal goals of {{cycleCode}} were reopened for changes. Please read the reason, edit and submit "
                        + "the goals again.");
        add(out, PEER_REVIEW_REQUESTED,
                "Bạn được mời đánh giá đồng nghiệp ({{cycleCode}})",
                "Bạn được mời viết đánh giá đồng nghiệp cho kỳ {{cycleCode}}. Đánh giá của bạn được ẩn danh với người được "
                        + "đánh giá.",
                "You are asked for a peer review ({{cycleCode}})",
                "You are asked to write a peer review for {{cycleCode}}. Your review is anonymous to the appraisee.");
        return out;
    }

    private static void add(List<NotificationTemplateDefinition> out, String event, String subjectVi, String bodyVi,
            String subjectEn, String bodyEn) {
        List<Placeholder> placeholders = List.of(CYCLE_CODE);
        out.add(new NotificationTemplateDefinition(event, "REMINDER", false, "IN_APP", "vi-VN", subjectVi, bodyVi,
                "TEXT", placeholders, false));
        out.add(new NotificationTemplateDefinition(event, "REMINDER", false, "IN_APP", "en-US", subjectEn, bodyEn,
                "TEXT", placeholders, false));
        out.add(new NotificationTemplateDefinition(event, "REMINDER", false, "EMAIL", "vi-VN", subjectVi,
                bodyVi + " {{deepLink}}", "TEXT", placeholders, false));
        out.add(new NotificationTemplateDefinition(event, "REMINDER", false, "EMAIL", "en-US", subjectEn,
                bodyEn + " {{deepLink}}", "TEXT", placeholders, false));
    }
}
