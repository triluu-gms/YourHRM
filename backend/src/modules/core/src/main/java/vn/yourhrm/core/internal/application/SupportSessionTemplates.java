package vn.yourhrm.core.internal.application;

import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.NotificationTemplateCatalogue;
import vn.yourhrm.core.api.NotificationTemplateDefinition;
import vn.yourhrm.core.api.NotificationTemplateDefinition.Placeholder;
import vn.yourhrm.core.api.NotificationTemplateDefinition.Placeholder.Kind;

/**
 * Templates of {@code core.SupportSessionEnded} (see {@link SupportSessionSummaryNotifier}); a separate bean because
 * the template registry is a dependency of the notification service the notifier itself uses.
 */
@Component
class SupportSessionTemplates implements NotificationTemplateCatalogue {

    private static final String SESSION_ENDED = SupportSessionSummaryNotifier.SESSION_ENDED;

    @Override
    public String module() {
        return "core";
    }

    @Override
    public List<NotificationTemplateDefinition> templates() {
        List<Placeholder> ph = List.of(new Placeholder("ticketRef", Kind.TEXT),
                new Placeholder("operatorName", Kind.TEXT), new Placeholder("endReason", Kind.TEXT),
                new Placeholder("requests", Kind.NUMBER), new Placeholder("changes", Kind.NUMBER),
                new Placeholder("exports", Kind.NUMBER));
        String bodyVi = "Phiên hỗ trợ của {{operatorName}} (ticket {{ticketRef}}) đã kết thúc ({{endReason}}): "
                + "{{requests}} truy cập, {{changes}} thay đổi, {{exports}} lần xuất dữ liệu.";
        String bodyEn = "The support session of {{operatorName}} (ticket {{ticketRef}}) ended ({{endReason}}): "
                + "{{requests}} accesses, {{changes}} changes, {{exports}} exports.";
        List<NotificationTemplateDefinition> out = new ArrayList<>();
        out.add(new NotificationTemplateDefinition(SESSION_ENDED, "SECURITY", true, "IN_APP", "vi-VN",
                "Phiên hỗ trợ đã kết thúc: {{ticketRef}}", bodyVi, "TEXT", ph, false));
        out.add(new NotificationTemplateDefinition(SESSION_ENDED, "SECURITY", true, "IN_APP", "en-US",
                "Support session ended: {{ticketRef}}", bodyEn, "TEXT", ph, false));
        out.add(new NotificationTemplateDefinition(SESSION_ENDED, "SECURITY", true, "EMAIL", "vi-VN",
                "Phiên hỗ trợ đã kết thúc: {{ticketRef}}", bodyVi + "\n\nXem nhật ký truy cập: {{deepLink}}", "TEXT",
                ph, false));
        out.add(new NotificationTemplateDefinition(SESSION_ENDED, "SECURITY", true, "EMAIL", "en-US",
                "Support session ended: {{ticketRef}}", bodyEn + "\n\nView the access log: {{deepLink}}", "TEXT", ph,
                false));
        // break-glass opened (BR-SAAS-036)
        List<Placeholder> bg = List.of(new Placeholder("incidentRef", Kind.TEXT), new Placeholder("reason", Kind.TEXT),
                new Placeholder("operatorName", Kind.TEXT), new Placeholder("approverName", Kind.TEXT),
                new Placeholder("accessMode", Kind.TEXT), new Placeholder("validTo", Kind.TEXT));
        String bgVi = "Nhân viên nhà cung cấp {{operatorName}} đã được {{approverName}} duyệt truy cập khẩn cấp "
                + "(break-glass) vào dữ liệu của công ty cho sự cố {{incidentRef}}: {{reason}}. Chế độ {{accessMode}}, "
                + "hết hạn {{validTo}}. Mọi thao tác được ghi trong nhật ký truy cập của nhà vận hành.";
        String bgEn = "Vendor staff {{operatorName}} was approved by {{approverName}} for emergency (break-glass) "
                + "access to your data for incident {{incidentRef}}: {{reason}}. Mode {{accessMode}}, until {{validTo}}. "
                + "Every action is in the operator access log.";
        String bgCode = BreakGlassNotifier.OPENED;
        out.add(new NotificationTemplateDefinition(bgCode, "SECURITY", true, "IN_APP", "vi-VN",
                "Truy cập khẩn cấp của nhà cung cấp: {{incidentRef}}", bgVi, "TEXT", bg, false));
        out.add(new NotificationTemplateDefinition(bgCode, "SECURITY", true, "IN_APP", "en-US",
                "Vendor emergency access: {{incidentRef}}", bgEn, "TEXT", bg, false));
        out.add(new NotificationTemplateDefinition(bgCode, "SECURITY", true, "EMAIL", "vi-VN",
                "Truy cập khẩn cấp của nhà cung cấp: {{incidentRef}}", bgVi + "\n\nXem nhật ký: {{deepLink}}", "TEXT",
                bg, false));
        out.add(new NotificationTemplateDefinition(bgCode, "SECURITY", true, "EMAIL", "en-US",
                "Vendor emergency access: {{incidentRef}}", bgEn + "\n\nView the log: {{deepLink}}", "TEXT", bg,
                false));
        // break-glass ended: session summary (D-dev3-05)
        List<Placeholder> be = List.of(new Placeholder("incidentRef", Kind.TEXT),
                new Placeholder("operatorName", Kind.TEXT), new Placeholder("endReason", Kind.TEXT),
                new Placeholder("requests", Kind.NUMBER), new Placeholder("changes", Kind.NUMBER),
                new Placeholder("exports", Kind.NUMBER));
        String beVi = "Truy cập khẩn cấp (break-glass) của {{operatorName}} cho sự cố {{incidentRef}} đã kết thúc "
                + "({{endReason}}): {{requests}} truy cập, {{changes}} thay đổi, {{exports}} lần xuất dữ liệu.";
        String beEn = "The emergency (break-glass) access of {{operatorName}} for incident {{incidentRef}} ended "
                + "({{endReason}}): {{requests}} accesses, {{changes}} changes, {{exports}} exports.";
        String beCode = BreakGlassNotifier.ENDED;
        out.add(new NotificationTemplateDefinition(beCode, "SECURITY", true, "IN_APP", "vi-VN",
                "Truy cập khẩn cấp đã kết thúc: {{incidentRef}}", beVi, "TEXT", be, false));
        out.add(new NotificationTemplateDefinition(beCode, "SECURITY", true, "IN_APP", "en-US",
                "Emergency access ended: {{incidentRef}}", beEn, "TEXT", be, false));
        out.add(new NotificationTemplateDefinition(beCode, "SECURITY", true, "EMAIL", "vi-VN",
                "Truy cập khẩn cấp đã kết thúc: {{incidentRef}}", beVi + "\n\nXem nhật ký: {{deepLink}}", "TEXT",
                be, false));
        out.add(new NotificationTemplateDefinition(beCode, "SECURITY", true, "EMAIL", "en-US",
                "Emergency access ended: {{incidentRef}}", beEn + "\n\nView the log: {{deepLink}}", "TEXT", be,
                false));
        // sign-in setting changed (D-dev3-10)
        List<Placeholder> so = List.of(new Placeholder("settings", Kind.TEXT), new Placeholder("alias", Kind.TEXT));
        String soVi = "Cấu hình đăng nhập SSO của công ty vừa thay đổi ({{settings}}; kết nối {{alias}}). "
                + "Nếu bạn không biết thay đổi này, hãy kiểm tra ngay màn hình SSO và nhật ký kiểm toán.";
        String soEn = "Your company's SSO sign-in settings changed ({{settings}}; connection {{alias}}). "
                + "If you do not know about this change, check the SSO screen and the audit log now.";
        String soCode = SsoSettingNotifier.CODE;
        out.add(new NotificationTemplateDefinition(soCode, "SECURITY", true, "IN_APP", "vi-VN",
                "Cấu hình SSO đã thay đổi", soVi, "TEXT", so, false));
        out.add(new NotificationTemplateDefinition(soCode, "SECURITY", true, "IN_APP", "en-US",
                "SSO settings changed", soEn, "TEXT", so, false));
        out.add(new NotificationTemplateDefinition(soCode, "SECURITY", true, "EMAIL", "vi-VN",
                "Cấu hình SSO đã thay đổi", soVi + "\n\nXem cấu hình: {{deepLink}}", "TEXT", so, false));
        out.add(new NotificationTemplateDefinition(soCode, "SECURITY", true, "EMAIL", "en-US",
                "SSO settings changed", soEn + "\n\nView the settings: {{deepLink}}", "TEXT", so, false));
        return out;
    }
}
