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
        return out;
    }
}
