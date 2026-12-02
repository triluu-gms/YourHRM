package vn.yourhrm.payroll.internal.infra;

import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.payroll.api.PayrollEvent;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.RequestOrigin;

/**
 * Payroll's transactional outbox (ADR-0028): the event row is inserted into {@code pay.outbox_event} in the Payroll
 * transaction of the change, so the change and its event commit or roll back together; the relay delivers it at least
 * once and consumers dedupe on {@code event_id}. The same event is also published in-process, wrapped in
 * {@link Published} so in-process listeners get the outbox event id as their dedupe key.
 */
@Component
public class PayOutbox {

    /** An event as published in-process, with the id of its outbox row ({@code event_id} of the envelope). */
    public record Published(UUID eventId, PayrollEvent event) {
    }

    private final PayDb db;
    private final JsonMapper json;
    private final ApplicationEventPublisher events;

    public PayOutbox(PayDb db, JsonMapper json, ApplicationEventPublisher events) {
        this.db = db;
        this.json = json;
        this.events = events;
    }

    /** @return the event id */
    public UUID publish(PayrollEvent event) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Payroll events are written inside the Payroll transaction of the change");
        }
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into pay.outbox_event (tenant_id, id, legal_entity_id, aggregate_type, aggregate_id,
                               event_type, schema_version, effective_date, correlation_id, payload)
                        values (:t, :id, :le, :at, :aid, :type, :sv, :eff, :corr, cast(:payload as jsonb))""")
                .param("t", event.tenantId()).param("id", id).param("le", event.legalEntityId())
                .param("at", event.aggregateType()).param("aid", event.aggregateId())
                .param("type", event.eventType()).param("sv", event.schemaVersion())
                .param("eff", event.effectiveDate())
                .param("corr", RequestOrigin.optional().map(RequestOrigin::correlationId).orElse(null))
                .param("payload", json.writeValueAsString(event))
                .update();
        events.publishEvent(new Published(id, event));
        return id;
    }
}
