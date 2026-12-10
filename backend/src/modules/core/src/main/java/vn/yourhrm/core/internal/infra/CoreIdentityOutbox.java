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
import vn.yourhrm.core.api.CoreEvents.RoleAssignmentChanged;
import vn.yourhrm.core.api.CoreEvents.RoleChanged;
import vn.yourhrm.core.api.CoreEvents.UserStatusChanged;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.RequestOrigin;

/**
 * Transactional outbox of the Core events the identity side consumes (ADR-0028, CO-06): {@code core.UserStatusChanged},
 * {@code core.RoleAssignmentChanged} and {@code core.RoleChanged} are written to {@code core.outbox_event} in the
 * transaction of the change (a synchronous listener of the in-process event, so the row commits or rolls back with
 * it), and the Phase-1 bus delivers them to SaaS ({@code saas.IdentitySync}: Keycloak login, sessions, MFA). The
 * payload carries ids and codes only (D7), never an e-mail or a name. Other Core events stay in-process.
 */
@Component
class CoreIdentityOutbox {

    private static final Logger log = LoggerFactory.getLogger(CoreIdentityOutbox.class);

    private final JdbcClient jdbc;
    private final CoreJson json;

    CoreIdentityOutbox(JdbcClient jdbc, CoreJson json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @EventListener
    void on(UserStatusChanged e) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("tenantId", e.tenantId());
        p.put("userAccountId", e.userAccountId());
        p.put("status", e.status());
        p.put("identityId", e.identityId());
        write(e.tenantId(), "core.user_account", e.userAccountId(), "core.UserStatusChanged", p);
    }

    @EventListener
    void on(RoleAssignmentChanged e) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("tenantId", e.tenantId());
        p.put("userAccountId", e.userAccountId());
        p.put("assignmentId", e.assignmentId());
        p.put("change", e.change());
        write(e.tenantId(), "core.user_account", e.userAccountId(), "core.RoleAssignmentChanged", p);
    }

    @EventListener
    void on(RoleChanged e) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("tenantId", e.tenantId());
        p.put("roleId", e.roleId());
        p.put("change", e.change());
        write(e.tenantId(), "core.role", e.roleId(), "core.RoleChanged", p);
    }

    private void write(UUID tenant, String aggregateType, UUID aggregateId, String type, Map<String, Object> payload) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            // RLS on core.outbox_event needs the transaction's tenant context; every Core write runs in one.
            log.warn("{} for tenant {} published outside a transaction; not outboxed", type, tenant);
            return;
        }
        jdbc.sql("""
                        insert into core.outbox_event (tenant_id, id, aggregate_type, aggregate_id, event_type,
                               correlation_id, payload)
                        values (:t, :id, :at, :aid, :type, :corr, cast(:payload as jsonb))""")
                .param("t", tenant).param("id", Ids.newId()).param("at", aggregateType).param("aid", aggregateId)
                .param("type", type)
                .param("corr", RequestOrigin.optional().map(RequestOrigin::correlationId).orElse(null))
                .param("payload", json.write(payload))
                .update();
    }
}
