package vn.yourhrm.core.internal.application;

import java.util.Set;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.core.internal.infra.CoreInbox;
import vn.yourhrm.shared.common.bus.BusConsumer;
import vn.yourhrm.shared.common.bus.BusEvent;

/**
 * CORE-P2-28: one master-data release notice job per tenant. The bus delivers
 * {@value MasterDataReleaseNoticeService#NOTICE_REQUESTED} in the tenant's context; the notice (retired references,
 * notification) is built in this transaction and deduped through {@code core.inbox_message} (the notice itself is
 * idempotent per tenant and release, too). A failure is thrown: the bus retries this tenant's job with back-off and
 * parks it DEAD after the last attempt, without touching the other tenants.
 */
@Component
class MasterDataReleaseNoticeConsumer implements BusConsumer {

    static final String NAME = "core.MasterDataReleaseNotice";

    private final MasterDataReleaseNoticeService notices;
    private final CoreInbox inbox;
    private final JsonMapper json;

    MasterDataReleaseNoticeConsumer(MasterDataReleaseNoticeService notices, CoreInbox inbox, JsonMapper json) {
        this.notices = notices;
        this.inbox = inbox;
        this.json = json;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public Set<String> eventTypes() {
        return Set.of(MasterDataReleaseNoticeService.NOTICE_REQUESTED);
    }

    @Override
    @Transactional
    public void handle(BusEvent event) {
        long releaseNo = json.readTree(event.payload()).path("releaseNo").asLong();
        if (releaseNo <= 0) {
            throw new IllegalArgumentException("Notice job without a release number: " + event.eventId());
        }
        inbox.handle(NAME, event.eventId(), event.eventType(), () -> notices.notifyTenant(releaseNo));
    }
}
