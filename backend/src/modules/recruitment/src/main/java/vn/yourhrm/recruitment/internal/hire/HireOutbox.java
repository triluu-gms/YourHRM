package vn.yourhrm.recruitment.internal.hire;

import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.recruitment.api.HireEvent;
import vn.yourhrm.recruitment.internal.infra.RecDb;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.RequestOrigin;

/**
 * Recruitment's transactional outbox (ADR-0028) for the hiring slice: the event row is inserted into
 * {@code rec.outbox_event} in the Recruitment transaction of the change, so the change and its event commit or roll
 * back together; the relay delivers it at least once and consumers dedupe on {@code event_id} (NFR-REC-005). The same
 * event is also published in-process.
 *
 * <p>REC-INTEGRATE: one module outbox when the four phase-2 slices are merged.
 */
@Component
public class HireOutbox {

    private final RecDb db;
    private final JsonMapper json;
    private final ApplicationEventPublisher events;

    public HireOutbox(RecDb db, JsonMapper json, ApplicationEventPublisher events) {
        this.db = db;
        this.json = json;
        this.events = events;
    }

    /** @return the event id (envelope {@code event_id}) */
    public UUID publish(HireEvent event) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Recruitment events are written inside the Recruitment transaction");
        }
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into rec.outbox_event (tenant_id, id, legal_entity_id, aggregate_type, aggregate_id,
                               event_type, schema_version, effective_date, correlation_id, payload)
                        values (:t, :id, :le, :at, :aid, :type, :sv, :eff, :corr, cast(:payload as jsonb))""")
                .param("t", event.tenantId()).param("id", id).param("le", event.legalEntityId())
                .param("at", event.aggregateType()).param("aid", event.aggregateId())
                .param("type", event.eventType()).param("sv", event.schemaVersion())
                .param("eff", event.effectiveDate())
                .param("corr", RequestOrigin.optional().map(RequestOrigin::correlationId).orElse(null))
                .param("payload", json.writeValueAsString(event))
                .update();
        events.publishEvent(event);
        return id;
    }
}
