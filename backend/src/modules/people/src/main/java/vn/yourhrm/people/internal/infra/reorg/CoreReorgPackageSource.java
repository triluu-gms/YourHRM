package vn.yourhrm.people.internal.infra.reorg;

import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.core.api.ReorgMappings;
import vn.yourhrm.people.api.ReorgPackageSource;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * {@link ReorgPackageSource} over Core's {@link ReorgMappings} (BR-PPL-039, BR-CORE-014). The reply
 * {@link #mappingCompleted} writes {@code core.*}: it runs in its own Core transaction after People's transaction has
 * committed (so a rolled-back run never completes a package). Core's bus consumer of
 * {@code people.ReorgMappingCompleted} makes the same call; Core ignores the second one (idempotent).
 */
@Component
class CoreReorgPackageSource implements ReorgPackageSource {

    private static final Logger log = LoggerFactory.getLogger(CoreReorgPackageSource.class);

    private final ReorgMappings mappings;
    private final TransactionTemplate coreTx;

    CoreReorgPackageSource(ReorgMappings mappings, PlatformTransactionManager coreTm) {
        this.mappings = mappings;
        this.coreTx = new TransactionTemplate(coreTm);
        this.coreTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Override
    public boolean available() {
        return true;
    }

    @Override
    public List<EmployeeMapping> employeeMappings(UUID packageId) {
        return mappings.employeeMappings(packageId).stream()
                .map(m -> new EmployeeMapping(m.mappingId(), m.employmentId(), m.assignmentKey(), m.fromOrgUnitId(),
                        m.toOrgUnitId(), m.toPositionId(), m.effectiveDate(), m.status()))
                .toList();
    }

    @Override
    public void mappingCompleted(UUID packageId, int moved, List<Failure> failures) {
        List<ReorgMappings.Failure> reported = failures.stream()
                .map(f -> new ReorgMappings.Failure(f.employmentId(), f.error())).toList();
        TenantContext ctx = TenantContext.current();
        Runnable reply = () -> TenantContext.runWith(ctx, () -> {
            try {
                coreTx.executeWithoutResult(s -> mappings.mappingCompleted(packageId, moved, reported));
            } catch (RuntimeException e) {
                // the people.ReorgMappingCompleted event still reaches Core through the bus
                log.warn("Reply of reorg package {} to Core failed", packageId, e);
            }
        });
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    reply.run();
                }
            });
        } else {
            reply.run();
        }
    }
}
