package vn.yourhrm.recruitment.internal.application;

import static vn.yourhrm.shared.auth.api.PermissionAction.CREATE;
import static vn.yourhrm.shared.auth.api.PermissionAction.UPDATE;
import static vn.yourhrm.shared.auth.api.PermissionAction.VIEW;
import static vn.yourhrm.shared.auth.api.PermissionAction.VIEW_SENSITIVE;
import static vn.yourhrm.shared.auth.api.PermissionDefinition.of;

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
        return List.of(
                of(RecruitmentPermissions.CANDIDATE_VIEW, VIEW, "Xem hồ sơ ứng viên", "View candidates"),
                of(RecruitmentPermissions.CANDIDATE_MANAGE, UPDATE, "Tạo và cập nhật hồ sơ ứng viên, CV",
                        "Create and change candidates and CVs"),
                of(RecruitmentPermissions.CANDIDATE_VIEW_SENSITIVE, VIEW_SENSITIVE, "Xem dữ liệu nhạy cảm của ứng viên",
                        "View sensitive candidate data").asSensitive(),
                of(RecruitmentPermissions.CANDIDATE_MERGE, UPDATE, "Gộp hồ sơ ứng viên trùng",
                        "Merge duplicate candidates").asPrivileged(),
                of(RecruitmentPermissions.COMPENSATION_VIEW, VIEW_SENSITIVE, "Xem mức lương mong muốn và đề nghị",
                        "View expected salary and offer amounts").asSensitive(),
                of(RecruitmentPermissions.APPLICATION_VIEW, VIEW, "Xem hồ sơ ứng tuyển", "View applications"),
                of(RecruitmentPermissions.APPLICATION_VIEW_ASSIGNED, VIEW,
                        "Xem hồ sơ ứng tuyển của tin được phân công", "View applications of assigned openings"),
                of(RecruitmentPermissions.APPLICATION_MANAGE, UPDATE, "Xử lý hồ sơ ứng tuyển (chuyển vòng, loại)",
                        "Process applications (move, reject)"),
                of(RecruitmentPermissions.PIPELINE_CONFIG_VIEW, VIEW, "Xem quy trình tuyển dụng và danh mục",
                        "View pipelines and recruitment lists"),
                of(RecruitmentPermissions.PIPELINE_CONFIG_MANAGE, UPDATE, "Cấu hình quy trình tuyển dụng và mẫu thư",
                        "Configure pipelines, reasons and message templates"),
                of(RecruitmentPermissions.CANDIDATE_MESSAGE_SEND, CREATE, "Gửi thư cho ứng viên",
                        "Send candidate messages"),
                of(RecruitmentPermissions.TALENT_POOL_VIEW, VIEW, "Xem kho ứng viên tiềm năng", "View talent pools"),
                of(RecruitmentPermissions.TALENT_POOL_MANAGE, UPDATE, "Quản lý kho ứng viên tiềm năng",
                        "Manage talent pools"),
                of(RecruitmentPermissions.PIPELINE_REPORT_VIEW, VIEW, "Xem báo cáo phễu tuyển dụng",
                        "View recruitment funnel reports"));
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
        return List.of(
                PermissionDefinition.of(RecruitmentPermissions.PREBOARDING_VIEW, PermissionAction.VIEW,
                        "Xem hồ sơ tiền nhận việc", "View pre-boarding"),
                PermissionDefinition.of(RecruitmentPermissions.PREBOARDING_VERIFY, PermissionAction.APPROVE,
                        "Xác minh hồ sơ tiền nhận việc", "Verify pre-boarding items"),
                PermissionDefinition.of(RecruitmentPermissions.PREBOARDING_VIEW_SENSITIVE,
                        PermissionAction.VIEW_SENSITIVE, "Xem dữ liệu nhạy cảm tiền nhận việc",
                        "View sensitive pre-boarding values").asSensitive(),
                PermissionDefinition.of(RecruitmentPermissions.PREBOARDING_CONFIG, PermissionAction.UPDATE,
                        "Cấu hình danh mục tiền nhận việc", "Configure the pre-boarding checklist"),
                PermissionDefinition.of(RecruitmentPermissions.HIRE_VIEW, PermissionAction.VIEW,
                        "Xem bàn giao tuyển dụng", "View hire hand-offs"),
                PermissionDefinition.of(RecruitmentPermissions.HIRE_EXECUTE, PermissionAction.EXECUTE,
                        "Thực hiện tuyển dụng (bàn giao)", "Hire (hand-off)"),
                PermissionDefinition.of(RecruitmentPermissions.HIRE_OVERRIDE, PermissionAction.APPROVE,
                        "Ép tuyển khi chưa đủ điều kiện", "Override hire readiness").asPrivileged(),
                PermissionDefinition.of(RecruitmentPermissions.HIRE_HANDOFF_PULL, PermissionAction.VIEW_SENSITIVE,
                        "Lấy dữ liệu bàn giao (dịch vụ Nhân sự)", "Pull hand-off data (People service)")
                        .asSensitive().asPrivileged(),
                PermissionDefinition.of(RecruitmentPermissions.REFERRAL_PROGRAM_VIEW, PermissionAction.VIEW,
                        "Xem chương trình giới thiệu", "View referral programmes"),
                PermissionDefinition.of(RecruitmentPermissions.REFERRAL_PROGRAM_UPDATE, PermissionAction.UPDATE,
                        "Cập nhật chương trình giới thiệu", "Update referral programmes"),
                PermissionDefinition.of(RecruitmentPermissions.REFERRAL_SUBMIT, PermissionAction.CREATE,
                        "Giới thiệu ứng viên", "Refer a candidate"),
                PermissionDefinition.of(RecruitmentPermissions.REFERRAL_VIEW, PermissionAction.VIEW,
                        "Xem giới thiệu ứng viên", "View referrals"),
                PermissionDefinition.of(RecruitmentPermissions.REFERRAL_UPDATE, PermissionAction.UPDATE,
                        "Xử lý giới thiệu ứng viên", "Handle referrals"),
                PermissionDefinition.of(RecruitmentPermissions.COST_VIEW, PermissionAction.VIEW,
                        "Xem chi phí tuyển dụng", "View recruitment cost"),
                PermissionDefinition.of(RecruitmentPermissions.COST_UPDATE, PermissionAction.UPDATE,
                        "Cập nhật chi phí tuyển dụng", "Update recruitment cost"),
                PermissionDefinition.of(RecruitmentPermissions.PRIVACY_VIEW, PermissionAction.VIEW,
                        "Xem tuân thủ dữ liệu ứng viên", "View candidate privacy"),
                PermissionDefinition.of(RecruitmentPermissions.PRIVACY_UPDATE, PermissionAction.UPDATE,
                        "Cập nhật đồng ý / cơ sở pháp lý ứng viên", "Update candidate consent references"),
                PermissionDefinition.of(RecruitmentPermissions.LEGAL_HOLD_UPDATE, PermissionAction.UPDATE,
                        "Tạm giữ pháp lý hồ sơ ứng viên", "Legal hold of candidates").asPrivileged(),
                PermissionDefinition.of(RecruitmentPermissions.CANDIDATE_DOCUMENT_VIEW, PermissionAction.VIEW,
                        "Xem CV / tài liệu ứng viên", "View candidate documents").asSensitive(),
                PermissionDefinition.of(RecruitmentPermissions.CANDIDATE_DOCUMENT_VIEW_SENSITIVE,
                        PermissionAction.VIEW_SENSITIVE, "Xem giấy tờ tùy thân / tài liệu nhạy cảm ứng viên",
                        "View candidate identity and sensitive documents").asSensitive(),
                PermissionDefinition.of(RecruitmentPermissions.HIRING_REPORT_VIEW, PermissionAction.VIEW,
                        "Xem báo cáo tuyển dụng (nguồn, chi phí, giới thiệu, đa dạng, tuân thủ)",
                        "View hiring reports"),
                PermissionDefinition.of(RecruitmentPermissions.PORTAL_KEY_MANAGE, PermissionAction.ADMIN,
                        "Quản lý khóa ký cổng ứng viên (xem phiên bản, xoay khóa)",
                        "Manage candidate portal signing keys (versions, rotation)").asPrivileged());
    }
}
