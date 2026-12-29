package vn.yourhrm.saas.internal.application.usage;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.internal.application.entitlement.EntitlementService;
import vn.yourhrm.saas.internal.domain.entitlement.Capabilities;
import vn.yourhrm.saas.internal.domain.entitlement.EntitlementRow;
import vn.yourhrm.saas.internal.infra.SaasInbox;
import vn.yourhrm.saas.internal.infra.SaasTransactional;
import vn.yourhrm.saas.internal.infra.usage.UsageStore;
import vn.yourhrm.shared.common.bus.BusConsumer;
import vn.yourhrm.shared.common.bus.BusEvent;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Billable count (process P4, D-10, BR-SAAS-013, CO-05): from People's month-end {@code people.HeadcountSnapshotTaken}
 * (employments ACTIVE on the last day of the month in one legal entity; a person in two legal entities counts in each;
 * SUSPENDED and pre-hire do not count), one {@code BILLABLE_PERSON} usage row per module the legal entity has on that
 * day (plan and entitlements, {@code module.*}). SaaS never reads {@code hr.*}: the event is the source. Daily
 * snapshots (not month-end) are not billed. {@code detail} holds counts only, never person ids.
 */
@Component
class BillableHeadcountConsumer implements BusConsumer {

    static final String NAME = "saas.BillableHeadcount";
    static final String EVENT = "people.HeadcountSnapshotTaken";
    private static final Set<String> BILLABLE_MODULES = Set.of("core", "hr", "att", "pay", "rec");

    private final SaasInbox inbox;
    private final UsageStore usage;
    private final EntitlementService entitlements;
    private final JsonMapper json;
    private final vn.yourhrm.saas.internal.application.billing.BillingExclusions exclusions;

    BillableHeadcountConsumer(SaasInbox inbox, UsageStore usage, EntitlementService entitlements, JsonMapper json,
            vn.yourhrm.saas.internal.application.billing.BillingExclusions exclusions) {
        this.exclusions = exclusions;
        this.inbox = inbox;
        this.usage = usage;
        this.entitlements = entitlements;
        this.json = json;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public Set<String> eventTypes() {
        return Set.of(EVENT);
    }

    @Override
    @SaasTransactional
    public void handle(BusEvent event) {
        inbox.handle(NAME, event.eventId(), event.eventType(), () -> apply(event));
    }

    private boolean apply(BusEvent event) {
        JsonNode p = json.readTree(event.payload());
        if (!p.path("monthEnd").asBoolean(false)) {
            return false;
        }
        // a tenant excluded from billing (sandbox, D-dev2-20) gets no usage row
        if (exclusions.excluded(TenantContext.current().tenantId())) {
            return false;
        }
        UUID le = UUID.fromString(p.path("legalEntityId").asString());
        LocalDate day = LocalDate.parse(p.path("snapshotDate").asString());
        long active = p.path("activeCount").asLong();
        Capabilities caps = entitlements.capabilities(le, day);
        List<String> modules = caps.features().entrySet().stream()
                .filter(e -> e.getKey().startsWith(EntitlementRow.MODULE_PREFIX) && e.getValue().enabled())
                .map(e -> e.getKey().substring(EntitlementRow.MODULE_PREFIX.length()))
                .filter(BILLABLE_MODULES::contains)
                .toList();
        if (modules.isEmpty()) {
            return false;
        }
        String detail = json.writeValueAsString(Map.of("active", active,
                "suspended", p.path("suspendedCount").asLong(), "preHire", p.path("preHireCount").asLong()));
        UUID tenant = TenantContext.current().tenantId();
        for (String module : modules) {
            usage.upsertBillable(tenant, day, module, le, active, event.eventId().toString(), detail);
        }
        return true;
    }
}
