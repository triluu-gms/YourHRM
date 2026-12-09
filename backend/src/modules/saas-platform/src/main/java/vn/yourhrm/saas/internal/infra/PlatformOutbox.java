package vn.yourhrm.saas.internal.infra;

import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.api.SaasEvent;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.RequestOrigin;

/**
 * The outbox of the operator back-office ({@link PlatformDb}): same table and envelope as {@link SaasOutbox}, written
 * in the platform transaction of the change. A global event ({@code tenantId} null, e.g. a published pack) is stored
 * with the sentinel tenant {@code sys.global_tenant_id()}. Also published in-process as {@link SaasOutbox.Published}.
 */
@Component
public class PlatformOutbox {

    private final PlatformDb db;
    private final JsonMapper json;
    private final ApplicationEventPublisher events;

    public PlatformOutbox(PlatformDb db, JsonMapper json, ApplicationEventPublisher events) {
        this.db = db;
        this.json = json;
        this.events = events;
    }

    public UUID publish(SaasEvent event) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Platform events are written inside the platform transaction");
        }
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into saas.outbox_event (tenant_id, id, legal_entity_id, aggregate_type, aggregate_id,
                               event_type, schema_version, effective_date, correlation_id, payload)
                        values (coalesce(:t, sys.global_tenant_id()), :id, :le, :at, :aid, :type, :sv, :eff, :corr,
                                cast(:payload as jsonb))""")
                .param("t", event.tenantId()).param("id", id).param("le", event.legalEntityId())
                .param("at", event.aggregateType()).param("aid", event.aggregateId())
                .param("type", event.eventType()).param("sv", event.schemaVersion())
                .param("eff", event.effectiveDate())
                .param("corr", RequestOrigin.optional().map(RequestOrigin::correlationId).orElse(null))
                .param("payload", json.writeValueAsString(event))
                .update();
        events.publishEvent(new SaasOutbox.Published(id, event));
        return id;
    }
}
