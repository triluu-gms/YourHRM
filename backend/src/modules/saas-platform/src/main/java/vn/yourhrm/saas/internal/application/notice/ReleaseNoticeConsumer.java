package vn.yourhrm.saas.internal.application.notice;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.api.ReleaseNoticePublished;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.shared.common.delivery.TenantNotices;
import vn.yourhrm.saas.internal.domain.ops.NoticeRules;
import vn.yourhrm.saas.internal.infra.SaasInbox;
import vn.yourhrm.saas.internal.infra.SaasTransactional;
import vn.yourhrm.shared.common.bus.BusConsumer;
import vn.yourhrm.shared.common.bus.BusEvent;

/**
 * A published release note / maintenance notice reaches every live tenant (US-SAAS-073): the holders of
 * {@code saas.release_notice.view} get it in-app and by e-mail.
 */
@Component
class ReleaseNoticeConsumer implements BusConsumer {

    static final String NAME = "saas.ReleaseNoticeNotice";
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
            .withZone(NoticeRules.VN);

    private final SaasInbox inbox;
    private final ObjectProvider<TenantNotices> notices;
    private final JsonMapper json;

    ReleaseNoticeConsumer(SaasInbox inbox, ObjectProvider<TenantNotices> notices, JsonMapper json) {
        this.inbox = inbox;
        this.notices = notices;
        this.json = json;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public Set<String> eventTypes() {
        return Set.of(ReleaseNoticePublished.TYPE);
    }

    @Override
    public GlobalDelivery globalDelivery() {
        return GlobalDelivery.EACH_TENANT;
    }

    @Override
    @SaasTransactional
    public void handle(BusEvent event) {
        inbox.handle(NAME, event.eventId(), event.eventType(), () -> {
            TenantNotices n = notices.getIfAvailable();
            if (n == null) {
                return false;
            }
            JsonNode p = json.readTree(event.payload());
            String kind = p.path("kind").asString();
            n.notify(new TenantNotices.Notice(TenantNotices.RELEASE_NOTICE_PUBLISHED,
                    SaasPermissions.RELEASE_NOTICE_VIEW, Map.of("kind", kind,
                            "titleVi", p.path("titleVi").asString(), "titleEn", p.path("titleEn").asString(),
                            "startsAt", TIME.format(Instant.parse(p.path("startsAt").asString()))),
                    "release_notice", event.aggregateId(), "/notices/" + event.aggregateId(),
                    "notice:" + event.aggregateId()));
            return true;
        });
    }
}
