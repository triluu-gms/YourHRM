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
        return List.of();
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
                        "View hiring reports"));
    }
}
