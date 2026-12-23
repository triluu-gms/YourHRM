package vn.yourhrm.core.internal.application;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.NotificationTemplateCatalogue;
import vn.yourhrm.core.api.NotificationTemplateDefinition;
import vn.yourhrm.core.api.NotificationTemplateDefinition.Placeholder;
import vn.yourhrm.core.api.NotificationTemplateDefinition.Placeholder.Kind;
import vn.yourhrm.core.api.SettingCatalogue;
import vn.yourhrm.core.api.SettingDefinition;
import vn.yourhrm.shared.workflow.api.ApproverResolver;
import vn.yourhrm.shared.workflow.api.ProcessTypeCatalogue;
import vn.yourhrm.shared.workflow.api.ProcessTypeDefinition;
import vn.yourhrm.shared.workflow.api.StepTemplate;
import vn.yourhrm.shared.workflow.api.WorkflowAction;

/**
 * What Core's access / notification / configuration features (Dev3 core-p2) register: the approval process type of
 * privileged role grants (BR-CORE-036), its settings, the notifications of grant decisions and expiry, and the daily
 * digest e-mail (BR-CORE-073). Mirrored in {@code dev/seed-dev-tenant.sql} §1c.
 */
@Component
public class AccessConfigCatalogues implements ProcessTypeCatalogue, SettingCatalogue, NotificationTemplateCatalogue {

    public static final String PROCESS_ROLE_GRANT = "core.ROLE_GRANT";
    public static final String SUBJECT_ROLE_GRANT = "core.role_grant_request";

    public static final String SETTING_APPROVAL_REQUIRED = "core.role_grant_approval_required";
    public static final String SETTING_REMINDER_DAYS = "core.role_grant_expiry_reminder_days";

    public static final String EVENT_GRANT_APPROVED = "core.RoleGrantApproved";
    public static final String EVENT_GRANT_REJECTED = "core.RoleGrantRejected";
    public static final String EVENT_GRANT_EXPIRING = "core.RoleGrantExpiring";
    public static final String EVENT_GRANT_EXPIRED = "core.RoleGrantExpired";
    public static final String EVENT_DIGEST = "core.NotificationDigest";

    /** Approvers of a privileged grant: the tenant owners; an owner requester self-approves (CORE-P2-01/02). */
    public static final String APPROVER_ROLE = "TENANT_OWNER";

    @Override
    public String module() {
        return "core";
    }

    @Override
    public List<ProcessTypeDefinition> processTypes() {
        return List.of(new ProcessTypeDefinition(PROCESS_ROLE_GRANT, "Cấp vai trò đặc quyền", "Privileged role grant",
                Map.of("type", "object"), List.of("roleCode", "scopeType"),
                Set.of(WorkflowAction.RETURN, WorkflowAction.REQUEST_INFO), false, false,
                List.of(new StepTemplate("owner", "Chủ sở hữu tenant duyệt", "Tenant owner approval",
                        ApproverResolver.of(ApproverResolver.Type.ROLE_IN_SCOPE, "roleCode", APPROVER_ROLE), true)))
                .withSelfApproval());
    }

    @Override
    public List<SettingDefinition> settings() {
        return List.of(
                new SettingDefinition(SETTING_APPROVAL_REQUIRED, "BOOL", List.of(), true, Set.of("TENANT"), false,
                        false, "Cấp vai trò đặc quyền phải được phê duyệt", "Grants of privileged roles need approval"),
                new SettingDefinition(SETTING_REMINDER_DAYS, "INT", List.of(), 7, Set.of("TENANT"), false, false,
                        "Số ngày nhắc trước khi vai trò có thời hạn hết hiệu lực",
                        "Days before the end of a time-bound role to remind the holder"));
    }

    @Override
    public List<NotificationTemplateDefinition> templates() {
        List<NotificationTemplateDefinition> out = new ArrayList<>();
        List<Placeholder> grant = List.of(new Placeholder("roleName", Kind.TEXT), new Placeholder("validTo", Kind.DATE));
        both(out, EVENT_GRANT_APPROVED, "SECURITY", true, grant,
                "Bạn được cấp vai trò {{roleName}}",
                "Yêu cầu cấp vai trò {{roleName}} đã được duyệt, hiệu lực đến {{validTo}}.",
                "You were granted the role {{roleName}}",
                "The grant of the role {{roleName}} was approved, valid until {{validTo}}.");
        both(out, EVENT_GRANT_REJECTED, "SECURITY", true, grant,
                "Yêu cầu cấp vai trò {{roleName}} không được duyệt",
                "Yêu cầu cấp vai trò {{roleName}} đã bị từ chối hoặc hủy.",
                "The grant of the role {{roleName}} was not approved",
                "The request to grant the role {{roleName}} was rejected or cancelled.");
        both(out, EVENT_GRANT_EXPIRING, "SECURITY", true, grant,
                "Vai trò {{roleName}} sắp hết hiệu lực",
                "Vai trò {{roleName}} của bạn hết hiệu lực từ {{validTo}}. Liên hệ quản trị nếu cần gia hạn.",
                "Your role {{roleName}} ends soon",
                "Your role {{roleName}} ends on {{validTo}}. Contact your administrator to extend it.");
        both(out, EVENT_GRANT_EXPIRED, "SECURITY", true, grant,
                "Vai trò {{roleName}} đã hết hiệu lực",
                "Vai trò {{roleName}} của bạn đã hết hiệu lực từ {{validTo}}.",
                "Your role {{roleName}} has ended",
                "Your role {{roleName}} ended on {{validTo}}.");
        List<Placeholder> digest = List.of(new Placeholder("count", Kind.NUMBER), new Placeholder("items", Kind.TEXT));
        both(out, EVENT_DIGEST, "DIGEST", false, digest,
                "Bản tổng hợp thông báo ({{count}})",
                "Bạn có {{count}} thông báo mới:\n{{items}}",
                "Your notification digest ({{count}})",
                "You have {{count}} new notifications:\n{{items}}");
        return out;
    }

    private static void both(List<NotificationTemplateDefinition> out, String event, String category, boolean mandatory,
            List<Placeholder> p, String subjectVi, String bodyVi, String subjectEn, String bodyEn) {
        out.add(new NotificationTemplateDefinition(event, category, mandatory, "IN_APP", "vi-VN", subjectVi, bodyVi,
                "TEXT", p, false));
        out.add(new NotificationTemplateDefinition(event, category, mandatory, "IN_APP", "en-US", subjectEn, bodyEn,
                "TEXT", p, false));
        out.add(new NotificationTemplateDefinition(event, category, mandatory, "EMAIL", "vi-VN", subjectVi,
                bodyVi + "\n\n{{deepLink}}", "TEXT", p, false));
        out.add(new NotificationTemplateDefinition(event, category, mandatory, "EMAIL", "en-US", subjectEn,
                bodyEn + "\n\n{{deepLink}}", "TEXT", p, false));
    }
}
