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
        return List.of();
    }

    /** Dev4: pre-boarding, hire hand-off, referrals, cost, privacy, reports. */
    private static List<PermissionDefinition> hiring() {
        return List.of();
    }
}
