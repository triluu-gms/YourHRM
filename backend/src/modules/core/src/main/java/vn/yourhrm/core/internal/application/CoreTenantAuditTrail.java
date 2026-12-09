package vn.yourhrm.core.internal.application;

import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.core.internal.infra.AuditWriter;
import vn.yourhrm.shared.common.audit.TenantAuditTrail;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Platform events SaaS writes into a tenant's audit store (BR-SAAS-085): operator accesses recorded outside a request
 * of the tenant API, e.g. the end of a support session or a break-glass access. Each in its own transaction in the
 * context of the named tenant (no user), so RLS confines the insert to that tenant.
 */
@Component
class CoreTenantAuditTrail implements TenantAuditTrail {

    private final AuditWriter audit;
    private final TransactionTemplate tx;

    CoreTenantAuditTrail(AuditWriter audit, PlatformTransactionManager transactionManager) {
        this.audit = audit;
        this.tx = new TransactionTemplate(transactionManager);
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Override
    public UUID append(UUID tenantId, UUID operatorId, UUID supportGrantId, String action, String objectType,
            UUID objectId, Map<String, String> details) {
        TenantContext ctx = new TenantContext(tenantId, null, null, null, null);
        try {
            return TenantContext.callWith(ctx, () -> tx.execute(s -> audit.append(new AuditWriter.Event(tenantId,
                    operatorId == null ? "SYSTEM" : "OPERATOR", null, operatorId, supportGrantId, action, "saas",
                    objectType, objectId, null, details == null ? Map.of() : details, false))));
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
