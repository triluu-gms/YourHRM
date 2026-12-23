package vn.yourhrm.people.internal.application.reorg;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import vn.yourhrm.people.api.IntegrationInbox.Outcome;
import vn.yourhrm.people.api.ReorgActivations;
import vn.yourhrm.people.api.ReorgMappingCompleted;
import vn.yourhrm.people.api.ReorgPackageSource;
import vn.yourhrm.people.api.ReorgPackageSource.EmployeeMapping;
import vn.yourhrm.people.internal.application.masschange.MassChangeRunner;
import vn.yourhrm.people.internal.application.masschange.MassChangeRunner.MassChangeFinished;
import vn.yourhrm.people.internal.infra.HrOutbox;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.people.internal.infra.integration.HrInbox;
import vn.yourhrm.people.internal.infra.masschange.MassChangeStore;
import vn.yourhrm.people.internal.infra.masschange.MassChangeStore.Batch;
import vn.yourhrm.people.internal.infra.masschange.MassChangeStore.Item;
import vn.yourhrm.people.internal.infra.masschange.MassChangeStore.NewItem;
import vn.yourhrm.people.internal.infra.masschange.MassChangeStore.Progress;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Dev1 ppl-p2, BR-PPL-039: reorg mapping. On {@code core.ReorgActivated} People reads the package's employee mappings
 * and runs them on the mass-change engine as an already approved REORG batch (the package was approved in Core):
 * every employee gets a new PRIMARY version with the target unit / position from the effective date and an individual
 * REORG decision. A mapping without a target is a FAILED row ({@code mapping-missing}) from the start. When the run
 * ends People publishes {@code people.ReorgMappingCompleted} (moved / failed + fix list) and replies to Core; after HR
 * fixes rows and re-runs the batch, both happen again.
 */
@Service
class ReorgMappingService implements ReorgActivations {

    private static final Logger log = LoggerFactory.getLogger(ReorgMappingService.class);
    static final String CONSUMER = "people.reorg";
    /** Mapping statuses Core may send that People does not move. */
    private static final Set<String> NOT_MOVED = Set.of("CANCELLED", "EXCLUDED", "SKIPPED");

    private final MassChangeStore store;
    private final MassChangeRunner runner;
    private final HrInbox inbox;
    private final HrOutbox outbox;
    private final ReorgPackageSource source;

    ReorgMappingService(MassChangeStore store, MassChangeRunner runner, HrInbox inbox, HrOutbox outbox,
            ObjectProvider<ReorgPackageSource> source) {
        this.store = store;
        this.runner = runner;
        this.inbox = inbox;
        this.outbox = outbox;
        this.source = source.getIfAvailable(() -> ReorgPackageSource.NONE);
    }

    @Override
    @HrTransactional
    public Outcome reorgActivated(UUID eventId, UUID packageId, String packageCode, LocalDate effectiveDate) {
        return inbox.handle(CONSUMER, eventId, "core.ReorgActivated", () -> {
            if (store.findByPackage(packageId).isPresent()) {
                return false;
            }
            Map<UUID, NewItem> items = new LinkedHashMap<>();
            for (EmployeeMapping m : source.employeeMappings(packageId)) {
                if (m.employmentId() == null || (m.status() != null && NOT_MOVED.contains(m.status()))
                        || items.containsKey(m.employmentId())) {
                    continue;   // one row per employee: its PRIMARY line (concurrent lines: see the report)
                }
                Map<String, Object> target = new LinkedHashMap<>();
                if (m.toOrgUnitId() != null) {
                    target.put("orgUnitId", m.toOrgUnitId().toString());
                }
                if (m.toPositionId() != null) {
                    target.put("positionId", m.toPositionId().toString());
                }
                if (m.effectiveDate() != null && !m.effectiveDate().equals(effectiveDate)) {
                    target.put("effectiveDate", m.effectiveDate().toString());
                }
                items.put(m.employmentId(), m.toOrgUnitId() == null
                        ? new NewItem(m.employmentId(), target, m.mappingId(), "FAILED", "mapping-missing",
                                "The package maps this employee to no target unit")
                        : new NewItem(m.employmentId(), target, m.mappingId(), "PENDING", null, null));
            }
            UUID id = Ids.newId();
            store.insertBatch(new Batch(id, "REORG", "Tái cơ cấu " + packageCode, null, "REORG", effectiveDate,
                    Map.of(), null, null, null, "APPROVED", null, packageId, packageCode, items.size(), 0, 0, 0, 0,
                    null, null, null, null, 0));
            store.insertItems(id, new ArrayList<>(items.values()));
            runner.startAfterCommit(id);
            return true;
        });
    }

    /** End of a REORG run (inside the People transaction that closes the batch). */
    @EventListener
    void on(MassChangeFinished e) {
        if (!"REORG".equals(e.kind()) || e.reorgPackageId() == null) {
            return;
        }
        Batch b = store.find(e.batchId()).orElseThrow();
        Progress p = store.progress(e.batchId());
        List<ReorgMappingCompleted.Failure> failures = new ArrayList<>();
        for (Item i : store.items(e.batchId(), "FAILED", 0, MAX_FAILURES)) {
            failures.add(new ReorgMappingCompleted.Failure(i.employmentId(), i.errorCode()));
        }
        outbox.publish(new ReorgMappingCompleted(TenantContext.current().tenantId(), e.reorgPackageId(),
                b.reorgPackageCode(), b.effectiveDate(), e.batchId(), p.total(), p.applied(), p.failed(), p.skipped(),
                failures), "reorg_package", e.reorgPackageId());
        try {
            // PPL-INTEGRATE: Core's ReorgMappings.mappingCompleted writes core.*; call it in a Core transaction
            source.mappingCompleted(e.reorgPackageId(), p.applied(), failures.stream()
                    .map(f -> new ReorgPackageSource.Failure(f.employmentId(), f.errorCode())).toList());
        } catch (RuntimeException ex) {
            log.warn("Reply of reorg package {} to Core failed", e.reorgPackageId(), ex);
        }
    }

    private static final int MAX_FAILURES = 100_000;
}
