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
        return List.of(
                PermissionDefinition.of(RecruitmentPermissions.PLAN_VIEW, PermissionAction.VIEW,
                        "Xem kế hoạch nhân sự", "View staffing plans"),
                PermissionDefinition.of(RecruitmentPermissions.PLAN_UPDATE, PermissionAction.UPDATE,
                        "Lập và trình duyệt kế hoạch nhân sự", "Prepare and submit staffing plans"),
                PermissionDefinition.of(RecruitmentPermissions.PLAN_COST_VIEW, PermissionAction.VIEW_SENSITIVE,
                        "Xem ngân sách chi phí nhân sự", "View staffing cost budgets").asSensitive(),
                PermissionDefinition.of(RecruitmentPermissions.REQUISITION_VIEW, PermissionAction.VIEW,
                        "Xem yêu cầu tuyển dụng", "View requisitions"),
                PermissionDefinition.of(RecruitmentPermissions.REQUISITION_CREATE, PermissionAction.CREATE,
                        "Tạo và trình duyệt yêu cầu tuyển dụng", "Raise and submit requisitions"),
                PermissionDefinition.of(RecruitmentPermissions.REQUISITION_UPDATE, PermissionAction.UPDATE,
                        "Tạm dừng, đóng, hủy yêu cầu tuyển dụng", "Hold, close or cancel requisitions"),
                PermissionDefinition.of(RecruitmentPermissions.REQUISITION_COMPENSATION_VIEW,
                        PermissionAction.VIEW_SENSITIVE, "Xem khoảng lương đề xuất của yêu cầu tuyển dụng",
                        "View requisition salary ranges").asSensitive(),
                PermissionDefinition.of(RecruitmentPermissions.OPENING_VIEW, PermissionAction.VIEW,
                        "Xem vị trí tuyển dụng và tin đăng", "View job openings and postings"),
                PermissionDefinition.of(RecruitmentPermissions.OPENING_UPDATE, PermissionAction.UPDATE,
                        "Tạo và cập nhật vị trí tuyển dụng", "Create and change job openings"),
                PermissionDefinition.of(RecruitmentPermissions.POSTING_PUBLISH, PermissionAction.EXECUTE,
                        "Đăng / gỡ tin tuyển dụng", "Publish and unpublish job postings"),
                PermissionDefinition.of(RecruitmentPermissions.INTERNAL_BOARD_SELF, PermissionAction.VIEW,
                        "Xem và ứng tuyển bảng tin nội bộ (ESS)", "View and apply on the internal job board (ESS)"),
                PermissionDefinition.of(RecruitmentPermissions.CAREER_SITE_SERVE, PermissionAction.EXECUTE,
                        "Phục vụ trang tuyển dụng (tài khoản dịch vụ)", "Serve the career site (service account)"),
                PermissionDefinition.of(RecruitmentPermissions.PLANNING_REPORT_VIEW, PermissionAction.VIEW,
                        "Xem báo cáo kế hoạch - thực tế và tuổi yêu cầu tuyển dụng",
                        "View plan-vs-actual and requisition ageing reports"));
    }

    /** Dev2: candidates, applications, pipeline, screening, communications. */
    private static List<PermissionDefinition> candidates() {
        return List.of();
    }

    /** Dev3: interviews, scorecards, assessments, offers. */
    private static List<PermissionDefinition> selection() {
        return List.of();
    }

    /** Dev4: pre-boarding, hire hand-off, referrals, cost, privacy, reports. */
    private static List<PermissionDefinition> hiring() {
        return List.of();
    }
}
