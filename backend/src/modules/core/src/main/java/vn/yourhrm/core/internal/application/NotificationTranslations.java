package vn.yourhrm.core.internal.application;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.NotificationTemplateDefinition;
import vn.yourhrm.shared.common.i18n.TranslationSource;

/**
 * Every module's notification and system e-mail templates (vi-VN / en-US) offered for the translation review
 * (US-SAAS-056): key {@code notification.<eventCode>.<channel>.subject|body}, module = the event code's prefix.
 */
@Component
class NotificationTranslations implements TranslationSource {

    private final NotificationTemplateRegistry templates;

    NotificationTranslations(NotificationTemplateRegistry templates) {
        this.templates = templates;
    }

    @Override
    public List<Entry> entries() {
        Map<String, String[]> texts = new LinkedHashMap<>();
        for (NotificationTemplateDefinition t : templates.all()) {
            String base = "notification." + t.eventCode() + "." + t.channel();
            int i = "en-US".equals(t.locale()) ? 1 : 0;
            texts.computeIfAbsent(base + ".subject", k -> new String[2])[i] = t.subject();
            texts.computeIfAbsent(base + ".body", k -> new String[2])[i] = t.body();
        }
        List<Entry> out = new ArrayList<>();
        texts.forEach((k, v) -> {
            String event = k.substring("notification.".length());
            out.add(new Entry(event.substring(0, event.indexOf('.')), k, v[0], v[1]));
        });
        return out;
    }
}
