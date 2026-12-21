package vn.yourhrm.shared.common.delivery;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * SPI through which SaaS (the platform) notifies a tenant's users (in-app and e-mail) without depending on Core: Core implements it
 * over its notification centre, and registers the texts of {@link #TEMPLATES} as the {@code saas} module's notification
 * templates. Called in the tenant's {@code TenantContext}, inside or outside a transaction.
 */
public interface TenantNotices {

    /**
     * Notifies every user of the bound tenant who holds {@code permission} tenant-wide.
     *
     * @param dedupeKey the same key for the same user within 24 hours is sent once (bus redelivery is harmless)
     * @return the number of users notified
     */
    int notify(Notice notice);

    /**
     * Notifies the named users of the bound tenant ({@code core.user_account} ids); {@link Notice#permission()} is
     * informative only. Returns the number of users notified (0 when not supported).
     */
    default int notifyUsers(Notice notice, java.util.Collection<UUID> userAccountIds) {
        return 0;
    }

    /** @param payload placeholder values only: codes, dates, numbers and titles (never personal data, D7) */
    record Notice(String eventCode, String permission, Map<String, Object> payload, String sourceRefType,
            UUID sourceRefId, String deepLink, String dedupeKey) {

        public Notice {
            Objects.requireNonNull(eventCode, "eventCode");
            Objects.requireNonNull(permission, "permission");
            payload = payload == null ? Map.of() : Map.copyOf(payload);
        }
    }

    /**
     * One SaaS notification event's texts (IN_APP and EMAIL, vi-VN and en-US; the e-mail adds the link line).
     * Placeholders {@code {{name}}} are plain text; {@code deepLink} is always available.
     */
    record Template(String eventCode, String category, List<String> placeholders, String subjectVi, String bodyVi,
            String linkVi, String subjectEn, String bodyEn, String linkEn) {
    }

    /** A new legal pack and its impact (US-SAAS-033, NFR-SAAS-016). */
    String LEGAL_PACK_PUBLISHED = "saas.LegalPackPublished";

    /** A release note or maintenance notice (US-SAAS-073). */
    String RELEASE_NOTICE_PUBLISHED = "saas.ReleaseNoticePublished";

    /** The vendor answered a support ticket or changed its status (US-SAAS-074). */
    String SUPPORT_TICKET_UPDATED = "saas.SupportTicketUpdated";

    /** The full tenant export (offboarding) is ready to download (BR-SAAS-018). */
    String TENANT_EXPORT_READY = "saas.TenantExportReady";

    /** An asynchronous or scheduled report export is ready (BR-SAAS-053 / 048). */
    String REPORT_EXPORT_READY = "saas.ReportExportReady";

    /** A scheduled report was paused: its owner may no longer run it (BR-SAAS-048, D-dev2-14). */
    String REPORT_SCHEDULE_PAUSED = "saas.ReportSchedulePaused";

    /** The tenant's sandbox is ready (BR-SAAS-031). */
    String TENANT_SANDBOX_READY = "saas.TenantSandboxReady";

    /** The tenant's sandbox ends in 7 days / 1 day (BR-SAAS-031, D-dev2-21). */
    String TENANT_SANDBOX_EXPIRING = "saas.TenantSandboxExpiring";

    /** A run of the integration hub failed (BR-SAAS-068). */
    String INTEGRATION_RUN_FAILED = "saas.IntegrationRunFailed";

    /** A webhook delivery failed every retry and was parked as a dead letter (BR-SAAS-058). */
    String WEBHOOK_DELIVERY_DEAD = "saas.WebhookDeliveryDead";

    List<Template> TEMPLATES = List.of(
            new Template(LEGAL_PACK_PUBLISHED, "SYSTEM",
                    List.of("packVersion", "title", "effectiveDate", "notice", "changedKeys"),
                    "Gói tham số pháp lý mới v{{packVersion}}: {{title}}",
                    "Gói tham số pháp lý v{{packVersion}} ({{title}}) có hiệu lực từ {{effectiveDate}} ({{notice}}). "
                            + "Tham số thay đổi: {{changedKeys}}. Hãy kiểm tra tác động tới bảng lương.",
                    "Xem tham số đang có hiệu lực: {{deepLink}}",
                    "New legal parameter pack v{{packVersion}}: {{title}}",
                    "Legal parameter pack v{{packVersion}} ({{title}}) applies from {{effectiveDate}} ({{notice}}). "
                            + "Changed parameters: {{changedKeys}}. Check the impact on your payroll.",
                    "View the parameters in effect: {{deepLink}}"),
            new Template(RELEASE_NOTICE_PUBLISHED, "ANNOUNCEMENT", List.of("kind", "titleVi", "titleEn", "startsAt"),
                    "{{kind}}: {{titleVi}}", "{{titleVi}} - bắt đầu lúc {{startsAt}} (giờ Việt Nam).",
                    "Xem chi tiết: {{deepLink}}",
                    "{{kind}}: {{titleEn}}", "{{titleEn}} - starts at {{startsAt}} (Vietnam time).",
                    "View the details: {{deepLink}}"),
            new Template(SUPPORT_TICKET_UPDATED, "SYSTEM", List.of("ticketNo", "status"),
                    "Yêu cầu hỗ trợ {{ticketNo}}: {{status}}", "Yêu cầu hỗ trợ {{ticketNo}} đã được cập nhật ({{status}}).",
                    "Xem yêu cầu: {{deepLink}}",
                    "Support ticket {{ticketNo}}: {{status}}", "Support ticket {{ticketNo}} was updated ({{status}}).",
                    "View the ticket: {{deepLink}}"),
            // D-dev2-09: the hand-over states the tenant's own statutory retention duty, the download deadline and the
            // planned deletion date; the wording lives in this template so that legal can change it [verify-legal].
            new Template(TENANT_EXPORT_READY, "SYSTEM", List.of("expiresAt", "purgeDueAt"),
                    "Bản xuất toàn bộ dữ liệu tenant đã sẵn sàng",
                    "Bản xuất toàn bộ dữ liệu của tenant đã sẵn sàng để tải về đến {{expiresAt}} (UTC). "
                            + "Dữ liệu của tenant dự kiến bị xóa vĩnh viễn từ {{purgeDueAt}} (UTC). Doanh nghiệp tự "
                            + "chịu trách nhiệm lưu trữ hồ sơ theo quy định của pháp luật (hồ sơ lương, kế toán, BHXH, "
                            + "hợp đồng lao động...) bằng bản xuất này.",
                    "Tải về: {{deepLink}}",
                    "The full tenant data export is ready",
                    "The full export of the tenant's data can be downloaded until {{expiresAt}} (UTC). The tenant's "
                            + "data is planned to be deleted permanently from {{purgeDueAt}} (UTC). The company remains "
                            + "responsible for keeping its records as the law requires (payroll, accounting, social "
                            + "insurance, labour contracts...) using this export.",
                    "Download: {{deepLink}}"),
            // D-dev2-15: the report's name, the data period and the link only: no figures, no names of people; the
            // link needs a sign-in and the permission, the file expires after 7 days and each download is audited.
            new Template(REPORT_EXPORT_READY, "SYSTEM", List.of("report", "period", "expiresAt"),
                    "Báo cáo {{report}} đã sẵn sàng",
                    "Tệp báo cáo {{report}} (kỳ dữ liệu {{period}}) đã sẵn sàng trong \"Bản xuất của tôi\", tải về "
                            + "được đến {{expiresAt}} (UTC) sau khi đăng nhập.",
                    "Mở bản xuất: {{deepLink}}",
                    "Report {{report}} is ready",
                    "The file of report {{report}} (data period {{period}}) is ready in \"My exports\" until "
                            + "{{expiresAt}} (UTC); sign in to download it.",
                    "Open the export: {{deepLink}}"),
            new Template(REPORT_SCHEDULE_PAUSED, "SYSTEM", List.of("schedule", "reason"),
                    "Lịch báo cáo {{schedule}} đã tạm dừng",
                    "Lịch báo cáo {{schedule}} đã tự tạm dừng vì người tạo lịch không còn được chạy báo cáo này "
                            + "({{reason}}). Lịch không tự bật lại.",
                    "Xem lịch: {{deepLink}}",
                    "Report schedule {{schedule}} was paused",
                    "Report schedule {{schedule}} was paused because its owner may no longer run this report "
                            + "({{reason}}). It is not resumed automatically.",
                    "View the schedule: {{deepLink}}"),
            new Template(TENANT_SANDBOX_READY, "SYSTEM", List.of("sandbox", "expiresAt"),
                    "Tenant sandbox {{sandbox}} đã sẵn sàng",
                    "Tenant sandbox {{sandbox}} (bản sao dữ liệu để thử cấu hình, import và đào tạo) đã sẵn sàng, "
                            + "dùng được đến {{expiresAt}} (UTC); sau đó sandbox bị xóa.",
                    "Xem sandbox: {{deepLink}}",
                    "Tenant sandbox {{sandbox}} is ready",
                    "The tenant sandbox {{sandbox}} (a copy of the data to try configuration, imports and training) "
                            + "is ready until {{expiresAt}} (UTC); then it is deleted.",
                    "View the sandbox: {{deepLink}}"),
            new Template(TENANT_SANDBOX_EXPIRING, "SYSTEM", List.of("sandbox", "days", "expiresAt"),
                    "Tenant sandbox {{sandbox}} sẽ kết thúc sau {{days}} ngày",
                    "Tenant sandbox {{sandbox}} kết thúc lúc {{expiresAt}} (UTC); sau đó sandbox và dữ liệu trong đó bị "
                            + "xóa. Sandbox không gia hạn được: nếu cần tiếp, hãy yêu cầu một sandbox mới.",
                    "Xem sandbox: {{deepLink}}",
                    "Tenant sandbox {{sandbox}} ends in {{days}} day(s)",
                    "Tenant sandbox {{sandbox}} ends at {{expiresAt}} (UTC); then the sandbox and its data are deleted. "
                            + "It cannot be extended: request a new sandbox if you need one.",
                    "View the sandbox: {{deepLink}}"),
            new Template(INTEGRATION_RUN_FAILED, "SYSTEM", List.of("connection", "connector", "operation"),
                    "Tích hợp {{connection}} gặp lỗi",
                    "Lần chạy {{operation}} của kết nối {{connection}} ({{connector}}) thất bại. Kiểm tra nhật ký và "
                            + "chạy lại.",
                    "Xem nhật ký: {{deepLink}}",
                    "Integration {{connection}} failed",
                    "The {{operation}} run of connection {{connection}} ({{connector}}) failed. Check the log and "
                            + "retry.",
                    "View the log: {{deepLink}}"),
            new Template(WEBHOOK_DELIVERY_DEAD, "SYSTEM", List.of("webhook", "eventType"),
                    "Webhook {{webhook}} không gửi được",
                    "Sự kiện {{eventType}} không gửi được tới webhook {{webhook}} sau mọi lần thử lại. Sửa hệ thống "
                            + "nhận rồi phát lại.",
                    "Xem danh sách gửi thất bại: {{deepLink}}",
                    "Webhook {{webhook}} cannot be delivered",
                    "Event {{eventType}} could not be delivered to webhook {{webhook}} after every retry. Fix the "
                            + "receiving system, then replay.",
                    "View the dead letters: {{deepLink}}"));
}
