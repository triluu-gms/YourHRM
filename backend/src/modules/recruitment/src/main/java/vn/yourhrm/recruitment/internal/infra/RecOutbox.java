package vn.yourhrm.recruitment.internal.infra;

import java.time.LocalDate;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.RequestOrigin;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Recruitment's one transactional outbox (ADR-0028): the event row goes into {@code rec.outbox_event} in the
 * Recruitment transaction of the change, so the change and its event commit or roll back together; the relay delivers
 * it at least once and consumers dedupe on {@code event_id} (NFR-REC-005). The same event is also published
 * in-process. No P3 and no salary amounts in payloads (D7). Every part of the module writes through this class.
 */
@Component
public class RecOutbox {

    private final RecDb db;
    private final JsonMapper json;
    private final ApplicationEventPublisher events;

    public RecOutbox(RecDb db, JsonMapper json, ApplicationEventPublisher events) {
        this.db = db;
        this.json = json;
        this.events = events;
    }

    /** @return the event id ({@code event_id} of the envelope) */
    public UUID publish(UUID tenantId, String eventType, int schemaVersion, String aggregateType, UUID aggregateId,
            UUID legalEntityId, LocalDate effectiveDate, Object event) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Recruitment events are written inside the Recruitment transaction");
        }
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into rec.outbox_event (tenant_id, id, legal_entity_id, aggregate_type, aggregate_id,
                               event_type, schema_version, effective_date, correlation_id, payload)
                        values (:t, :id, :le, :at, :aid, :type, :sv, :eff, :corr, cast(:payload as jsonb))""")
                .param("t", tenantId == null ? TenantContext.current().tenantId() : tenantId).param("id", id)
                .param("le", legalEntityId).param("at", aggregateType).param("aid", aggregateId)
                .param("type", eventType).param("sv", schemaVersion).param("eff", effectiveDate)
                .param("corr", RequestOrigin.optional().map(RequestOrigin::correlationId).orElse(null))
                .param("payload", json.writeValueAsString(event))
                .update();
        events.publishEvent(event);
        return id;
    }
}
