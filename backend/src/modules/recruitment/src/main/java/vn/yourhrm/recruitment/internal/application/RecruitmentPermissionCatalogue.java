package vn.yourhrm.recruitment.internal.application;

import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.shared.auth.api.PermissionAction;
import vn.yourhrm.shared.auth.api.PermissionCatalogue;
import vn.yourhrm.shared.auth.api.PermissionDefinition;

/**
 * Recruitment's permission catalogue, registered by Core into {@code core.permission}. Each work slice fills only its
 * own method (keeps the four phase-2 dev branches mergeable).
 */
@Component
class RecruitmentPermissionCatalogue implements PermissionCatalogue {

    @Override
    public String module() {
        return "rec";
    }

    @Override
    public List<PermissionDefinition> permissions() {
        List<PermissionDefinition> all = new ArrayList<>();
        all.addAll(planning());
        all.addAll(candidates());
        all.addAll(selection());
        all.addAll(hiring());
        return List.copyOf(all);
    }

    /** Dev1: staffing plans, requisitions, openings, postings, career site. */
    private static List<PermissionDefinition> planning() {
        return List.of();
    }

    /** Dev2: candidates, applications, pipeline, screening, communications. */
    private static List<PermissionDefinition> candidates() {
        return List.of();
    }

    /** Dev3: interviews, scorecards, assessments, offers. */
    private static List<PermissionDefinition> selection() {
        return List.of(
                PermissionDefinition.of(RecruitmentPermissions.INTERVIEW_VIEW, PermissionAction.VIEW,
                        "Xem lịch phỏng vấn", "View interviews"),
                PermissionDefinition.of(RecruitmentPermissions.INTERVIEW_MANAGE, PermissionAction.UPDATE,
                        "Lên lịch và quản lý phỏng vấn", "Schedule and manage interviews"),
                PermissionDefinition.of(RecruitmentPermissions.SCORECARD_SUBMIT, PermissionAction.CREATE,
                        "Chấm phiếu đánh giá phỏng vấn của mình", "Submit own interview scorecards"),
                PermissionDefinition.of(RecruitmentPermissions.SCORECARD_VIEW, PermissionAction.VIEW,
                        "Xem tất cả phiếu đánh giá phỏng vấn", "View all interview scorecards"),
                PermissionDefinition.of(RecruitmentPermissions.ASSESSMENT_VIEW, PermissionAction.VIEW,
                        "Xem bài đánh giá năng lực", "View assessments"),
                PermissionDefinition.of(RecruitmentPermissions.ASSESSMENT_MANAGE, PermissionAction.UPDATE,
                        "Giao và ghi kết quả bài đánh giá", "Assign assessments and record results"),
                PermissionDefinition.of(RecruitmentPermissions.OFFER_VIEW, PermissionAction.VIEW,
                        "Xem thư mời nhận việc", "View offers"),
                PermissionDefinition.of(RecruitmentPermissions.OFFER_MANAGE, PermissionAction.UPDATE,
                        "Lập và gửi thư mời nhận việc", "Draft and send offers"),
                PermissionDefinition.of(RecruitmentPermissions.OFFER_COMPENSATION_VIEW, PermissionAction.VIEW_SENSITIVE,
                        "Xem mức lương trong thư mời nhận việc", "View offer compensation").asSensitive(),
                PermissionDefinition.of(RecruitmentPermissions.OFFER_RESPOND, PermissionAction.UPDATE,
                        "Ghi nhận phản hồi của ứng viên với thư mời", "Record candidate responses to offers"),
                PermissionDefinition.of(RecruitmentPermissions.SELECTION_REPORT_VIEW, PermissionAction.VIEW,
                        "Xem báo cáo thư mời và hoạt động phỏng vấn", "View offer and interviewer reports"));
    }

    /** Dev4: pre-boarding, hire hand-off, referrals, cost, privacy, reports. */
    private static List<PermissionDefinition> hiring() {
        return List.of();
    }
}
