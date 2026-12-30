package vn.yourhrm.saas.internal.application.lifecycle;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.saas.internal.application.billing.BillingExclusions;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.shared.common.tenancy.PlatformContext;

/**
 * D-dev2-20 (BR-SAAS-031): a sandbox tenant is never billed: no usage rows, no metering, no invoice. Reads
 * {@code saas.tenant.is_sandbox} through the platform pool (the caller may be bound to another tenant, or to none, as in
 * the nightly runs). The flag is set when the tenant is created and never changes, so the answer is cached.
 * {@link Primary} over the default {@code NoBillingExclusions}, whatever the order the two beans are created in.
 */
@Component
@Primary
class SandboxBillingExclusions implements BillingExclusions {

    private static final String PURPOSE = "billing-exclusions";

    private final PlatformDb db;
    private final TransactionTemplate tx;
    private final Map<UUID, Boolean> sandbox = new ConcurrentHashMap<>();

    SandboxBillingExclusions(PlatformDb db, @Qualifier(PlatformDb.TX) PlatformTransactionManager tm) {
        this.db = db;
        this.tx = new TransactionTemplate(tm);
        this.tx.setReadOnly(true);
    }

    @Override
    public boolean excluded(UUID tenantId) {
        if (tenantId == null) {
            return false;
        }
        return sandbox.computeIfAbsent(tenantId, this::read);
    }

    private Boolean read(UUID tenantId) {
        try {
            Boolean b = PlatformContext.call(PURPOSE, () -> tx.execute(s -> db.jdbc()
                    .sql("select is_sandbox from saas.tenant where id = :t").param("t", tenantId)
                    .query(Boolean.class).optional().orElse(false)));
            return Boolean.TRUE.equals(b);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
