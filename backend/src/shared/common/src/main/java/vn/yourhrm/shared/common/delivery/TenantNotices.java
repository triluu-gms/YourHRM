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
