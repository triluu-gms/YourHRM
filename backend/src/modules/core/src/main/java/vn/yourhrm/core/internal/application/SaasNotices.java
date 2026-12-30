package vn.yourhrm.core.internal.application;

import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.NotificationTemplateCatalogue;
import vn.yourhrm.core.api.NotificationTemplateDefinition;
import vn.yourhrm.core.api.NotificationTemplateDefinition.Placeholder;
import org.springframework.beans.factory.ObjectProvider;
import vn.yourhrm.core.api.Notifications;
import vn.yourhrm.shared.common.delivery.TenantNotices;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;

/**
 * Core's side of the SaaS {@link TenantNotices} SPI: SaaS's notification texts become the {@code saas} module's
 * templates, and a notice goes to the tenant-wide holders of a permission through the notification centre (in-app
 * plus e-mail through the SaaS delivery adapter).
 */
@Component
class SaasNotices implements TenantNotices, NotificationTemplateCatalogue {

    // lazy: the notification service needs the template registry, which collects this catalogue
    private final ObjectProvider<Notifications> notifications;

    SaasNotices(ObjectProvider<Notifications> notifications) {
        this.notifications = notifications;
    }

    @Override
    public int notify(Notice n) {
        Notifications.SendResult r = notifications.getObject().send(new Notifications.SendRequest(n.eventCode(), "saas",
                new Notifications.Recipients(null, List.of(Notifications.Audience.permission(n.permission(),
                        new AuthorizationTarget.Tenant()))),
                n.payload(), n.sourceRefType(), n.sourceRefId(), n.deepLink(), n.dedupeKey(), null));
        return r.notificationIds().size();
    }

    @Override
    public int notifyUsers(Notice n, java.util.Collection<java.util.UUID> userAccountIds) {
        if (userAccountIds == null || userAccountIds.isEmpty()) {
            return 0;
        }
        Notifications.SendResult r = notifications.getObject().send(new Notifications.SendRequest(n.eventCode(), "saas",
                new Notifications.Recipients(java.util.Set.copyOf(userAccountIds), List.of()), n.payload(),
                n.sourceRefType(), n.sourceRefId(), n.deepLink(), n.dedupeKey(), null));
        return r.notificationIds().size();
    }

    @Override
    public String module() {
        return "saas";
    }

    @Override
    public List<NotificationTemplateDefinition> templates() {
        List<NotificationTemplateDefinition> out = new ArrayList<>();
        for (Template t : TEMPLATES) {
            List<Placeholder> ph = t.placeholders().stream()
                    .map(p -> new Placeholder(p, Placeholder.Kind.TEXT)).toList();
            out.add(new NotificationTemplateDefinition(t.eventCode(), t.category(), true, "IN_APP", "vi-VN",
                    t.subjectVi(), t.bodyVi(), "TEXT", ph, false));
            out.add(new NotificationTemplateDefinition(t.eventCode(), t.category(), true, "IN_APP", "en-US",
                    t.subjectEn(), t.bodyEn(), "TEXT", ph, false));
            out.add(new NotificationTemplateDefinition(t.eventCode(), t.category(), true, "EMAIL", "vi-VN",
                    t.subjectVi(), t.bodyVi() + "\n\n" + t.linkVi(), "TEXT", ph, false));
            out.add(new NotificationTemplateDefinition(t.eventCode(), t.category(), true, "EMAIL", "en-US",
                    t.subjectEn(), t.bodyEn() + "\n\n" + t.linkEn(), "TEXT", ph, false));
        }
        return out;
    }
}
