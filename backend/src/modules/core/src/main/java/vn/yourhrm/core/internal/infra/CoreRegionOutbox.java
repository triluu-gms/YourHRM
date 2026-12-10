package vn.yourhrm.core.internal.infra;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import vn.yourhrm.core.api.CoreEvents.LegalEntityRegionChanged;
import vn.yourhrm.core.api.CoreEvents.LocationRegionChanged;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.RequestOrigin;

/**
 * Transactional outbox of the minimum-wage region changes (BR-CORE-007, ADR-0028): {@link LocationRegionChanged} is
 * written to {@code core.outbox_event} as {@code core.LocationChanged} with {@code subtype = LocationRegionChanged}, and
 * {@link LegalEntityRegionChanged} as {@code core.LegalEntityChanged} with {@code subtype = LegalEntityRegionChanged},
 * in the transaction that detected the change (an address change, or the {@code saas.LegalParameterPackPublished}
 * recompute), so Payroll / People can run their minimum-wage checks from the bus. Codes, ids and dates only (D7).
 */
@Component
class CoreRegionOutbox {

    private static final Logger log = LoggerFactory.getLogger(CoreRegionOutbox.class);

    private final JdbcClient jdbc;
    private final CoreJson json;

    CoreRegionOutbox(JdbcClient jdbc, CoreJson json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @EventListener
    void on(LocationRegionChanged e) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("tenantId", e.tenantId());
        p.put("subtype", "LocationRegionChanged");
        p.put("locationId", e.locationId());
        p.put("legalEntityId", e.legalEntityId());
        p.put("effectiveFrom", e.effectiveFrom().toString());
        p.put("previousRegion", e.previousRegion());
        p.put("region", e.region());
        p.put("packVersion", e.packVersion());
        p.put("cause", e.cause());
        write(e.tenantId(), e.legalEntityId(), "core.location", e.locationId(), "core.LocationChanged", e, p);
    }

    @EventListener
    void on(LegalEntityRegionChanged e) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("tenantId", e.tenantId());
        p.put("subtype", "LegalEntityRegionChanged");
        p.put("legalEntityId", e.legalEntityId());
        p.put("effectiveFrom", e.effectiveFrom().toString());
        p.put("previousRegion", e.previousRegion());
        p.put("region", e.region());
        p.put("packVersion", e.packVersion());
        p.put("cause", e.cause());
        write(e.tenantId(), e.legalEntityId(), "core.legal_entity", e.legalEntityId(), "core.LegalEntityChanged", e,
                p);
    }

    private void write(UUID tenant, UUID legalEntity, String aggregateType, UUID aggregateId, String type,
            Object event, Map<String, Object> payload) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
            log.warn("{} for tenant {} published outside a read-write transaction; not outboxed",
                    event.getClass().getSimpleName(), tenant);
            return;
        }
        jdbc.sql("""
                        insert into core.outbox_event (tenant_id, id, legal_entity_id, aggregate_type, aggregate_id,
                               event_type, effective_date, correlation_id, payload)
                        values (:t, :id, :le, :at, :aid, :type, cast(:eff as date), :corr, cast(:payload as jsonb))""")
                .param("t", tenant).param("id", Ids.newId()).param("le", legalEntity).param("at", aggregateType)
                .param("aid", aggregateId).param("type", type).param("eff", payload.get("effectiveFrom"))
                .param("corr", RequestOrigin.optional().map(RequestOrigin::correlationId).orElse(null))
                .param("payload", json.write(payload))
                .update();
    }
}
