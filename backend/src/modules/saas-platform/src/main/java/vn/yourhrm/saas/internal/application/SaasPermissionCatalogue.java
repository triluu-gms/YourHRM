package vn.yourhrm.saas.internal.application;


import static vn.yourhrm.shared.auth.api.PermissionAction.DELETE;
import static vn.yourhrm.shared.auth.api.PermissionAction.EXECUTE;
import static vn.yourhrm.shared.auth.api.PermissionAction.EXPORT;
import static vn.yourhrm.shared.auth.api.PermissionAction.EXECUTE;
import static vn.yourhrm.shared.auth.api.PermissionAction.EXPORT;
import static vn.yourhrm.shared.auth.api.PermissionAction.APPROVE;
import static vn.yourhrm.shared.auth.api.PermissionAction.CREATE;
import static vn.yourhrm.shared.auth.api.PermissionAction.UPDATE;
import static vn.yourhrm.shared.auth.api.PermissionAction.VIEW;
import static vn.yourhrm.shared.auth.api.PermissionDefinition.of;

import java.util.List;
import org.springframework.stereotype.Component;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.shared.auth.api.PermissionCatalogue;
import vn.yourhrm.shared.auth.api.PermissionDefinition;

/** The SaaS Platform permission catalogue, registered by Core into {@code core.permission}. */
@Component
class SaasPermissionCatalogue implements PermissionCatalogue {

    @Override
    public String module() {
        return "saas";
    }

    @Override
    public List<PermissionDefinition> permissions() {
        return List.of(
                of(SaasPermissions.LEGAL_PARAM_VIEW, VIEW, "Xem tham số pháp lý đang có hiệu lực và ghi đè",
                        "View the legal parameters in effect and the overrides"),
                of(SaasPermissions.LEGAL_PARAM_OVERRIDE, UPDATE, "Lập và trình duyệt ghi đè tham số pháp lý",
                        "Draft and submit legal parameter overrides"),
                of(SaasPermissions.TENANT_SETTINGS_UPDATE, UPDATE, "Thay đổi thiết lập chung của tenant",
                        "Change the tenant settings"),
                of(SaasPermissions.SUPPORT_GRANT_VIEW, VIEW, "Xem quyền truy cập hỗ trợ của nhà vận hành",
                        "View the platform support grants").asPrivileged(),
                of(SaasPermissions.SUPPORT_GRANT_REVOKE, UPDATE, "Thu hồi quyền truy cập hỗ trợ",
                        "Revoke a platform support grant").asPrivileged(),
                of(SaasPermissions.OPERATOR_ACCESS_LOG_VIEW, VIEW, "Xem nhật ký truy cập của nhà vận hành",
                        "View the operator access log").asPrivileged(),
                of(SaasPermissions.OPERATOR_ACCESS_LOG_EXPORT, EXPORT, "Xuất nhật ký truy cập của nhà vận hành",
                        "Export the operator access log").asPrivileged(),
                of(SaasPermissions.IDENTITY_POLICY_VIEW, VIEW, "Xem chính sách đăng nhập, MFA và phiên",
                        "View the sign-in, MFA and session policy"),
                of(SaasPermissions.IDENTITY_POLICY_UPDATE, UPDATE, "Thay đổi chính sách đăng nhập, MFA và phiên",
                        "Change the sign-in, MFA and session policy").asPrivileged(),
                of(SaasPermissions.USER_SESSION_REVOKE, DELETE, "Buộc đăng xuất người dùng",
                        "Force users to sign out"),
                of(SaasPermissions.USER_MFA_RESET, UPDATE, "Đặt lại MFA của người dùng",
                        "Reset a user's MFA").asPrivileged(),
                of(SaasPermissions.ESS_ACTIVATION_VIEW, VIEW, "Xem kích hoạt tài khoản ESS",
                        "View ESS account activations"),
                of(SaasPermissions.ESS_ACTIVATION_EXECUTE, EXECUTE, "Gửi kích hoạt tài khoản ESS",
                        "Send ESS account activations"),
                of(SaasPermissions.SECURITY_REPORT_VIEW, VIEW, "Xem báo cáo bảo mật và đăng nhập",
                        "View the security and sign-in report"),
                of(SaasPermissions.SECURITY_REPORT_EXPORT, EXPORT, "Xuất báo cáo bảo mật và đăng nhập",
                        "Export the security and sign-in report"),
                of(SaasPermissions.PRIVACY_VIEW, VIEW, "Xem sổ đăng ký quyền riêng tư (danh mục dữ liệu, sự đồng ý, DSR)",
                        "View the privacy registers (data inventory, consent, DSR)"),
                of(SaasPermissions.CONSENT_NOTICE_UPDATE, UPDATE, "Quản lý mục đích và nội dung thông báo đồng ý",
                        "Manage consent purposes and notices"),
                of(SaasPermissions.DSR_MANAGE, EXECUTE, "Xử lý yêu cầu của chủ thể dữ liệu (DPO)",
                        "Handle data subject requests (DPO)").asPrivileged(),
                of(SaasPermissions.PRIVACY_SELF, UPDATE, "Quản lý sự đồng ý và yêu cầu dữ liệu của bản thân",
                        "Manage own consents and data requests"),
                of(SaasPermissions.REPORT_VIEW, VIEW, "Xem danh mục báo cáo và xem trước báo cáo",
                        "View the report catalogue and preview reports"),
                of(SaasPermissions.REPORT_EXPORT, EXPORT, "Xuất báo cáo và danh sách ra Excel, PDF, CSV",
                        "Export reports and lists to Excel, PDF, CSV").asSensitive(),
                of(SaasPermissions.OUTPUT_FILE_VIEW, VIEW, "Xem và tải file đầu ra (ngân hàng, GL, thuế)",
                        "View and download output files (bank, GL, tax)").asSensitive(),
                of(SaasPermissions.OUTPUT_FILE_UPDATE, UPDATE, "Đánh dấu file đầu ra đã tải lên",
                        "Mark output files uploaded"),
                of(SaasPermissions.STATUTORY_TEMPLATE_VIEW, VIEW, "Xem mẫu biểu theo luật định và kiểm tra file XML",
                        "View statutory templates and validate XML files"),
                of(SaasPermissions.GOLIVE_VIEW, VIEW, "Xem chương trình go-live và số dư đầu kỳ",
                        "View the go-live programme and opening balances"),
                of(SaasPermissions.GOLIVE_UPDATE, UPDATE, "Quản lý kế hoạch go-live, tổng kiểm soát và điều chỉnh",
                        "Manage go-live plans, control totals and adjustments"),
                of(SaasPermissions.GOLIVE_SIGNOFF, APPROVE, "Ký xác nhận đối soát go-live",
                        "Sign off the go-live reconciliation"),
                of(SaasPermissions.GOLIVE_ADJUSTMENT_APPROVE, APPROVE, "Phê duyệt lô điều chỉnh số dư đầu kỳ",
                        "Approve opening-balance adjustment batches"),
                of(SaasPermissions.RELEASE_NOTICE_VIEW, VIEW, "Xem release note và thông báo bảo trì",
                        "View release notes and maintenance notices"),
                of(SaasPermissions.JOB_VIEW, VIEW, "Xem các job của tenant", "View the tenant's jobs"),
                of(SaasPermissions.JOB_UPDATE, UPDATE, "Thử lại hoặc hủy job", "Retry or cancel jobs"),
                of(SaasPermissions.FEATURE_TOGGLE_UPDATE, UPDATE, "Đăng ký sớm thay đổi tính toán",
                        "Opt in early to calculation changes"),
                of(SaasPermissions.SUPPORT_TICKET_VIEW, VIEW, "Xem yêu cầu hỗ trợ", "View support tickets"),
                of(SaasPermissions.SUPPORT_TICKET_CREATE, CREATE, "Gửi yêu cầu hỗ trợ", "Open support tickets"),
                of(SaasPermissions.FORM_LAYOUT_VIEW, VIEW, "Xem tùy biến biểu mẫu và các phiên bản",
                        "View the form customisations and their versions"),
                of(SaasPermissions.FORM_LAYOUT_UPDATE, UPDATE, "Tùy biến, phát hành và hoàn tác biểu mẫu",
                        "Customise, publish and revert forms"),
                of(SaasPermissions.WHITE_LABEL_VIEW, VIEW, "Xem thương hiệu riêng và tên miền riêng",
                        "View the white-label branding and custom domain"),
                of(SaasPermissions.WHITE_LABEL_UPDATE, UPDATE, "Thay đổi thương hiệu riêng, tên miền gửi e-mail và tên miền riêng",
                        "Change the white-label branding, sender domain and custom domain").asPrivileged(),
                of(SaasPermissions.MAIL_SETTINGS_VIEW, VIEW, "Xem thiết lập người gửi e-mail",
                        "View the e-mail sender settings"),
                of(SaasPermissions.MAIL_SETTINGS_UPDATE, UPDATE, "Thay đổi thiết lập người gửi e-mail",
                        "Change the e-mail sender settings"),
                of(SaasPermissions.BILLING_VIEW, VIEW, "Xem thuê bao, mức sử dụng, hóa đơn và thanh toán",
                        "View the subscription, usage, invoices and payments"),
                of(SaasPermissions.BILLING_UPDATE, UPDATE, "Đổi gói, áp mã khuyến mại, thanh toán hóa đơn",
                        "Change plan, apply promotion codes, pay invoices").asPrivileged(),
                of(SaasPermissions.OWNERSHIP_TRANSFER, UPDATE, "Chuyển quyền sở hữu tenant",
                        "Transfer the tenant ownership").asPrivileged(),
                of(SaasPermissions.OFFBOARDING_VIEW, VIEW, "Xem offboarding: bản xuất dữ liệu, lưu giữ, chứng nhận xóa",
                        "View offboarding: data exports, retention, purge certificate"),
                of(SaasPermissions.TENANT_EXPORT, EXECUTE, "Xuất toàn bộ dữ liệu tenant (Chủ tài khoản)",
                        "Export all tenant data (Tenant Owner)").asPrivileged(),
                of(SaasPermissions.LEGAL_HOLD_UPDATE, UPDATE, "Đặt và gỡ lưu giữ theo pháp lý (legal hold)",
                        "Place and release legal holds").asPrivileged(),
                of(SaasPermissions.RETENTION_RUN, EXECUTE, "Chạy job lưu trữ và xóa/ẩn danh hóa",
                        "Run the retention and erasure job").asPrivileged(),
                of(SaasPermissions.REPORT_SCHEDULE_UPDATE, UPDATE, "Đặt lịch chạy báo cáo",
                        "Schedule reports"),
                of(SaasPermissions.SANDBOX_CREATE, CREATE, "Yêu cầu tenant sandbox",
                        "Request a sandbox tenant").asPrivileged(),
                of(SaasPermissions.API_CLIENT_VIEW, VIEW, "Xem API client và số liệu sử dụng",
                        "View API clients and their usage"),
                of(SaasPermissions.API_CLIENT_UPDATE, UPDATE, "Tạo, xoay vòng và thu hồi API client",
                        "Create, rotate and revoke API clients").asPrivileged(),
                of(SaasPermissions.WEBHOOK_VIEW, VIEW, "Xem webhook và nhật ký gửi", "View webhooks and deliveries"),
                of(SaasPermissions.WEBHOOK_UPDATE, UPDATE, "Quản lý webhook và phát lại",
                        "Manage webhooks and replay deliveries").asPrivileged(),
                of(SaasPermissions.INTEGRATION_VIEW, VIEW, "Xem kết nối tích hợp và lịch sử chạy",
                        "View integration connections and runs"),
                of(SaasPermissions.INTEGRATION_UPDATE, UPDATE, "Cấu hình kết nối tích hợp và thông tin xác thực",
                        "Configure integration connections and credentials").asPrivileged(),
                of(SaasPermissions.MESSAGING_CHANNEL_VIEW, VIEW, "Xem kênh nhắn tin và trạng thái gửi",
                        "View messaging channels and delivery status"),
                of(SaasPermissions.MESSAGING_CHANNEL_UPDATE, UPDATE, "Cấu hình kênh SMS, Zalo, push",
                        "Configure the SMS, Zalo and push channels").asPrivileged(),
                of(SaasPermissions.REPORT_DESIGN_CREATE, CREATE, "Thiết kế, lưu và chia sẻ báo cáo",
                        "Design, save and share reports"),
                of(SaasPermissions.DASHBOARD_VIEW, VIEW, "Xem dashboard theo vai trò", "View role dashboards"),
                of(SaasPermissions.DASHBOARD_UPDATE, UPDATE, "Tạo và chia sẻ dashboard",
                        "Create and share dashboards"),
                of(SaasPermissions.ANALYTICS_VIEW, VIEW, "Xem phân tích nhân sự", "View HR analytics").asSensitive());
    }
}
