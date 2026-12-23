package vn.yourhrm.people.internal.application.documents;

import java.util.List;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.NotificationTemplateCatalogue;
import vn.yourhrm.core.api.NotificationTemplateDefinition;
import vn.yourhrm.core.api.NotificationTemplateDefinition.Placeholder;
import vn.yourhrm.core.api.NotificationTemplateDefinition.Placeholder.Kind;

/** Notifications of the documents stream (Dev2 ppl-p2): letter request decided, e-signature finished. */
@Component
class DocumentNotificationTemplates implements NotificationTemplateCatalogue {

    @Override
    public String module() {
        return "hr";
    }

    @Override
    public List<NotificationTemplateDefinition> templates() {
        List<Placeholder> letter = List.of(new Placeholder("letterType", Kind.TEXT),
                new Placeholder("outcome", Kind.TEXT));
        List<Placeholder> esign = List.of(new Placeholder("subjectType", Kind.TEXT),
                new Placeholder("reference", Kind.TEXT), new Placeholder("outcome", Kind.TEXT));
        return List.of(
                tpl(DocumentKeys.EVENT_LETTER_DECIDED, "vi-VN", "Kết quả yêu cầu văn bản nhân sự",
                        "Yêu cầu văn bản ({{letterType}}) của bạn: {{outcome}}.", letter),
                tpl(DocumentKeys.EVENT_LETTER_DECIDED, "en-US", "HR letter request decided",
                        "Your letter request ({{letterType}}): {{outcome}}.", letter),
                tpl(DocumentKeys.EVENT_ESIGN_DONE, "vi-VN", "Kết quả ký điện tử",
                        "Văn bản {{subjectType}} {{reference}}: {{outcome}}.", esign),
                tpl(DocumentKeys.EVENT_ESIGN_DONE, "en-US", "E-signature finished",
                        "{{subjectType}} {{reference}}: {{outcome}}.", esign));
    }

    private static NotificationTemplateDefinition tpl(String event, String locale, String subject, String body,
            List<Placeholder> ph) {
        return new NotificationTemplateDefinition(event, "WORKFLOW", false, "IN_APP", locale, subject, body, "TEXT",
                ph, false);
    }
}
