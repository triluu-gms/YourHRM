package vn.yourhrm.people.internal.application.masschange;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.people.internal.application.assignment.AssignmentService;
import vn.yourhrm.people.internal.application.assignment.AssignmentService.Applied;
import vn.yourhrm.people.internal.application.assignment.AssignmentService.Attributes;
import vn.yourhrm.people.internal.application.assignment.AssignmentService.ChangeRequest;
import vn.yourhrm.people.internal.application.assignment.ChangeReasonCatalogue;
import vn.yourhrm.people.internal.domain.assignment.ChangeReason;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.assignment.AssignmentRow;
import vn.yourhrm.people.internal.infra.assignment.AssignmentStore;
import vn.yourhrm.people.internal.infra.masschange.MassChangeStore;
import vn.yourhrm.people.internal.infra.masschange.MassChangeStore.Batch;
import vn.yourhrm.people.internal.infra.masschange.MassChangeStore.Item;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Dev1 ppl-p2, NFR-PPL-004: the asynchronous execution of an approved mass change (and of a reorg mapping run): every
 * PENDING row in its own People transaction (inside a Core one, for the decision number and audit), at most
 * {@code yhrm.people.mass-change.parallelism} rows at a time on virtual threads, so one bad row never stops the others
 * and progress is visible while it runs. A row's business error ({@link ApiException}) is kept as its error code and
 * message (fix list). At the end the batch is COMPLETED or COMPLETED_WITH_ERRORS and {@link MassChangeFinished} is
 * published inside that transaction (the reorg mapping replies to Core from it).
 */
@Component
public class MassChangeRunner {

    private static final Logger log = LoggerFactory.getLogger(MassChangeRunner.class);

    /** In-process: a run of a batch ended (published in the People transaction that closes it). */
    public record MassChangeFinished(UUID tenantId, UUID batchId, String kind, UUID reorgPackageId) {
    }

    private final MassChangeStore store;
    private final AssignmentStore assignments;
    private final AssignmentService service;
    private final ChangeReasonCatalogue reasons;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate hrTx;
    private final TransactionTemplate coreTx;
    private final int parallelism;
    private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();

    public MassChangeRunner(MassChangeStore store, AssignmentStore assignments, AssignmentService service,
            ChangeReasonCatalogue reasons, ApplicationEventPublisher events,
            @Qualifier(HrDb.TX) PlatformTransactionManager hrTm, PlatformTransactionManager coreTm,
            @Value("${yhrm.people.mass-change.parallelism:3}") int parallelism) {
        this.store = store;
        this.assignments = assignments;
        this.service = service;
        this.reasons = reasons;
        this.events = events;
        this.hrTx = new TransactionTemplate(hrTm);
        this.hrTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.coreTx = new TransactionTemplate(coreTm);
        this.coreTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.parallelism = Math.max(1, parallelism);
    }

    /** Runs the APPROVED batch on a worker once the current transaction commits (at once without one). */
    public void startAfterCommit(UUID batchId) {
        TenantContext ctx = TenantContext.current();
        Runnable task = () -> workers.submit(() -> TenantContext.runWith(ctx, () -> {
            try {
                run(batchId);
            } catch (RuntimeException e) {
                log.error("Mass change {} run failed", batchId, e);
            }
        }));
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    task.run();
                }
            });
        } else {
            task.run();
        }
    }

    /** Runs an APPROVED batch now, in the calling thread (the worker, or a test). */
    public void run(UUID batchId) {
        Batch batch = hrTx.execute(s -> {
            Batch b = store.lock(batchId).orElse(null);
            if (b == null || !"APPROVED".equals(b.status())) {
                return null;
            }
            store.started(batchId);
            return b;
        });
        if (batch == null) {
            return;
        }
        ChangeReason reason = "REORG".equals(batch.kind()) ? reorgReason()
                : hrTx.execute(s -> reasons.require(batch.reasonCode(), batch.effectiveDate()));
        List<UUID> ids = hrTx.execute(s -> store.itemIds(batchId, "PENDING"));
        Semaphore permits = new Semaphore(parallelism);
        try (ExecutorService rows = Executors.newVirtualThreadPerTaskExecutor()) {
            TenantContext ctx = TenantContext.current();
            for (UUID itemId : ids) {
                permits.acquireUninterruptibly();
                rows.submit(() -> TenantContext.runWith(ctx, () -> {
                    try {
                        processItem(batch, reason, itemId);
                    } finally {
                        permits.release();
                    }
                }));
            }
        }
        hrTx.executeWithoutResult(s -> {
            store.lock(batchId);
            store.finished(batchId, store.progress(batchId));
            events.publishEvent(new MassChangeFinished(TenantContext.current().tenantId(), batchId, batch.kind(),
                    batch.reorgPackageId()));
        });
    }

    private static ChangeReason reorgReason() {
        return ChangeReason.DEFAULTS.stream().filter(r -> "REORG".equals(r.code())).findFirst().orElseThrow();
    }

    private void processItem(Batch batch, ChangeReason reason, UUID itemId) {
        try {
            coreTx.executeWithoutResult(c -> hrTx.executeWithoutResult(s -> {
                Item item = store.lockItem(itemId).orElse(null);
                if (item == null || !"PENDING".equals(item.status())) {
                    return;
                }
                LocalDate date = effectiveDate(batch, item);
                ChangeRequest req = request(batch, item, date);
                Applied applied = service.applyPreApproved(item.employmentId(), reason, req,
                        "REORG".equals(batch.kind()) ? "REORG" : "APP", batch.workflowInstanceId());
                store.applied(itemId, applied.row().id(), applied.decisionId());
            }));
        } catch (ApiException e) {
            hrTx.executeWithoutResult(s -> store.failed(itemId, e.code(), e.getMessage()));
        } catch (RuntimeException e) {
            log.warn("Mass change {} row {} failed", batch.id(), itemId, e);
            hrTx.executeWithoutResult(s -> store.failed(itemId, "internal-error", e.getClass().getSimpleName()));
        }
    }

    /** A reorg mapping row may carry its own effective date (Core mapping), else the batch's. */
    private static LocalDate effectiveDate(Batch batch, Item item) {
        Object d = item.target().get("effectiveDate");
        return d == null ? batch.effectiveDate() : LocalDate.parse(d.toString());
    }

    /**
     * The change of one row: the employee's primary version on the date with the batch template and the row's
     * overrides on top. A new position without a named manager re-derives the manager from the position hierarchy;
     * a new cost centre replaces the split.
     */
    private ChangeRequest request(Batch batch, Item item, LocalDate date) {
        if (item.target().containsKey("error")) {
            throw ApiException.unprocessable(item.target().get("error").toString(),
                    "The mapping of this employee is incomplete; fix the target first");
        }
        AssignmentRow p = assignments.primaryOn(item.employmentId(), date).orElseThrow(() ->
                ApiException.unprocessable("no-assignment-at-date", "No primary assignment on " + date));
        Map<String, Object> m = new LinkedHashMap<>(batch.template());
        m.putAll(item.target());
        UUID position = has(m, "positionId") ? uuid(m, "positionId") : p.positionId();
        boolean positionChanged = !Objects.equals(position, p.positionId());
        UUID manager = has(m, "managerEmploymentId") ? uuid(m, "managerEmploymentId")
                : positionChanged ? null : p.managerEmploymentId();
        boolean ccChanged = has(m, "costCentreId");
        Attributes a = new Attributes(has(m, "orgUnitId") ? uuid(m, "orgUnitId") : p.orgUnitId(), position,
                has(m, "jobTitleId") ? uuid(m, "jobTitleId") : p.jobTitleId(),
                has(m, "gradeId") ? uuid(m, "gradeId") : p.gradeId(), manager,
                has(m, "locationId") ? uuid(m, "locationId") : p.locationId(),
                ccChanged ? uuid(m, "costCentreId") : p.costCentreId(), ccChanged ? List.of() : p.costSplit(),
                p.fte() == null ? BigDecimal.ONE : p.fte());
        return new ChangeRequest(batch.reasonCode(), date, null, a, null, null, null, batch.signatoryName(),
                batch.signatoryTitle(), batch.comment() == null ? batch.title() : batch.comment());
    }

    private static boolean has(Map<String, Object> m, String k) {
        return m.containsKey(k);
    }

    private static UUID uuid(Map<String, Object> m, String k) {
        Object v = m.get(k);
        return v == null ? null : UUID.fromString(v.toString());
    }
}
