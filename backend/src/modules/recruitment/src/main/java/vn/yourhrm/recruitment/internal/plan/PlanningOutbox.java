package vn.yourhrm.recruitment.internal.plan;

import java.time.LocalDate;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.recruitment.internal.infra.RecDb;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.RequestOrigin;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Transactional outbox of the planning slice (ADR-0028): the event row goes into {@code rec.outbox_event} in the
 * Recruitment transaction of the change and the same event is published in-process. No P3 and no salary amounts in
 * payloads (D7).
 *
 * <p>REC-INTEGRATE: one Recruitment outbox for all slices (merge with the other slices' writers).
 */
@Component
public class PlanningOutbox {

    private final RecDb db;
    private final JsonMapper json;
    private final ApplicationEventPublisher events;

    public PlanningOutbox(RecDb db, JsonMapper json, ApplicationEventPublisher events) {
        this.db = db;
        this.json = json;
        this.events = events;
    }

    /** @return the event id ({@code event_id} of the envelope) */
    public UUID publish(String eventType, String aggregateType, UUID aggregateId, UUID legalEntityId,
            LocalDate effectiveDate, Object event) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Recruitment events are written inside the Recruitment transaction");
        }
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into rec.outbox_event (tenant_id, id, legal_entity_id, aggregate_type, aggregate_id,
                               event_type, schema_version, effective_date, correlation_id, payload)
                        values (:t, :id, :le, :at, :aid, :type, 1, :eff, :corr, cast(:payload as jsonb))""")
                .param("t", TenantContext.current().tenantId()).param("id", id).param("le", legalEntityId)
                .param("at", aggregateType).param("aid", aggregateId).param("type", eventType)
                .param("eff", effectiveDate)
                .param("corr", RequestOrigin.optional().map(RequestOrigin::correlationId).orElse(null))
                .param("payload", json.writeValueAsString(event))
                .update();
        events.publishEvent(event);
        return id;
    }
}
