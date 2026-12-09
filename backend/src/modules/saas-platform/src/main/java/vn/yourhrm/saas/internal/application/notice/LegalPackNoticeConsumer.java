package vn.yourhrm.saas.internal.application.notice;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.api.LegalParameterPackPublished;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.shared.common.delivery.TenantNotices;
import vn.yourhrm.saas.internal.domain.ops.NoticeRules;
import vn.yourhrm.saas.internal.infra.SaasInbox;
import vn.yourhrm.saas.internal.infra.SaasTransactional;
import vn.yourhrm.shared.common.bus.BusConsumer;
import vn.yourhrm.shared.common.bus.BusEvent;

/**
 * Tenant admins hear of a new legal pack and its impact (US-SAAS-033, NFR-SAAS-016): {@code
 * saas.LegalParameterPackPublished} reaches every live tenant ({@code EACH_TENANT}); the holders of
 * {@code saas.legal_param.view} get an in-app notice and an e-mail naming the pack, its earliest effective date, the
 * changed keys and the notice class: NOTICE (at least {@code yhrm.saas.legal-packs.notice-lead-days}, default 7, days
 * ahead), SHORT_NOTICE (fewer) or RETROACTIVE (the date has passed; Payroll's and People's own pack consumers open the
 * retro work for the affected periods). A pack without changed values notifies nobody.
 */
@Component
class LegalPackNoticeConsumer implements BusConsumer {

    static final String NAME = "saas.LegalPackNotice";
    static final int MAX_KEYS_TEXT = 300;

    private final SaasInbox inbox;
    private final ObjectProvider<TenantNotices> notices;
    private final JsonMapper json;
    private final int leadDays;

    LegalPackNoticeConsumer(SaasInbox inbox, ObjectProvider<TenantNotices> notices, JsonMapper json,
            @Value("${yhrm.saas.legal-packs.notice-lead-days:7}") int leadDays) {
        this.inbox = inbox;
        this.notices = notices;
        this.json = json;
        this.leadDays = leadDays;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public Set<String> eventTypes() {
        return Set.of(LegalParameterPackPublished.TYPE);
    }

    @Override
    public GlobalDelivery globalDelivery() {
        return GlobalDelivery.EACH_TENANT;
    }

    @Override
    @SaasTransactional
    public void handle(BusEvent event) {
        inbox.handle(NAME, event.eventId(), event.eventType(), () -> notify(event));
    }

    private boolean notify(BusEvent event) {
        JsonNode p = json.readTree(event.payload());
        JsonNode eff = p.get("effectiveDate");
        TenantNotices n = notices.getIfAvailable();
        if (eff == null || eff.isNull() || n == null) {
            return false;
        }
        LocalDate effective = LocalDate.parse(eff.asString());
        LocalDate published = event.occurredAt().atZone(NoticeRules.VN).toLocalDate();
        String notice = classify(published, effective, leadDays);
        List<String> keys = new ArrayList<>();
        p.path("changedKeys").forEach(k -> keys.add(k.asString()));
        String keyText = String.join(", ", keys);
        if (keyText.length() > MAX_KEYS_TEXT) {
            keyText = keyText.substring(0, MAX_KEYS_TEXT) + "...";
        }
        long version = p.path("packVersion").asLong();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("packVersion", Long.toString(version));
        payload.put("title", p.path("packCode").asString("VN") + " v" + version);
        payload.put("effectiveDate", effective.toString());
        payload.put("notice", notice);
        payload.put("changedKeys", keyText.isEmpty() ? "-" : keyText);
        n.notify(new TenantNotices.Notice(TenantNotices.LEGAL_PACK_PUBLISHED, SaasPermissions.LEGAL_PARAM_VIEW,
                payload, "legal_param_pack", event.aggregateId(),
                "/settings/legal-parameters?asOf=" + effective, "legal-pack:" + version));
        return true;
    }

    /** NOTICE (≥ lead days ahead), SHORT_NOTICE (0..lead-1 days ahead) or RETROACTIVE, with the day count. */
    static String classify(LocalDate published, LocalDate effective, int leadDays) {
        long days = ChronoUnit.DAYS.between(published, effective);
        if (days < 0) {
            return "RETROACTIVE " + days + "d";
        }
        return (days >= leadDays ? "NOTICE " : "SHORT_NOTICE ") + days + "d";
    }
}
