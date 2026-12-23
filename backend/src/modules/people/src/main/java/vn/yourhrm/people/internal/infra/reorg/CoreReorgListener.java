package vn.yourhrm.people.internal.infra.reorg;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.core.api.OrgRestructured;
import vn.yourhrm.people.api.ReorgActivations;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * In-process consumer of Core's {@link OrgRestructured} ({@code core.ReorgActivated}, BR-PPL-039): once Core's
 * activation has committed, a package with employee mappings is handed to {@link ReorgActivations} (inbox
 * {@code people.reorg}, one run per package) in a new Core + People transaction pair. The event id is derived from the
 * package, so a second activation event of the same package is a duplicate. Failures are logged: the package stays
 * ACTIVATING in Core and HR sees it there.
 */
@Component
class CoreReorgListener {

    private static final Logger log = LoggerFactory.getLogger(CoreReorgListener.class);

    private final ReorgActivations activations;
    private final TransactionTemplate hrTx;
    private final TransactionTemplate coreTx;

    CoreReorgListener(ReorgActivations activations, @Qualifier(HrDb.TX) PlatformTransactionManager hrTm,
            PlatformTransactionManager coreTm) {
        this.activations = activations;
        this.hrTx = new TransactionTemplate(hrTm);
        this.hrTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.coreTx = new TransactionTemplate(coreTm);
        this.coreTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** The inbox id of a package's activation (stable across redeliveries of the in-process event). */
    static UUID eventId(UUID packageId) {
        return UUID.nameUUIDFromBytes((OrgRestructured.TYPE + ":" + packageId).getBytes(StandardCharsets.UTF_8));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(OrgRestructured e) {
        if (e.employeeMappingCount() <= 0) {
            return;
        }
        TenantContext ctx = TenantContext.optional().filter(c -> c.tenantId().equals(e.tenantId()))
                .orElseGet(() -> new TenantContext(e.tenantId(), null, "people.reorg", null, null));
        TenantContext.runWith(ctx, () -> {
            try {
                coreTx.executeWithoutResult(c -> hrTx.executeWithoutResult(s -> activations.reorgActivated(
                        eventId(e.packageId()), e.packageId(), e.packageCode(), e.effectiveDate())));
            } catch (RuntimeException ex) {
                log.warn("Reorg package {} could not be mapped by People", e.packageId(), ex);
            }
        });
    }
}
