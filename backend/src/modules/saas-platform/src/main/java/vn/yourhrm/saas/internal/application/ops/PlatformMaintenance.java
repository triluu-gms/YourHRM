package vn.yourhrm.saas.internal.application.ops;

import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import vn.yourhrm.saas.internal.infra.ops.MaintenanceStore;
import vn.yourhrm.saas.internal.infra.ops.MaintenanceStore.PartitionResult;

/**
 * Nightly housekeeping of what SaaS owns (DESIGN §9.1, §10.2): outbox / inbox partitions of every module schema
 * (created {@code days-ahead} ahead, dropped after retention unless an event is still unpublished or awaited by an
 * unfinished delivery), the monthly partitions of {@code saas.usage_record}, and finished jobs older than
 * {@code job-keep-days}. Each step is idempotent and runs in its own transaction; one failing step does not stop the
 * others. Partitions of business tables stay with their owner module (e.g. {@code att.maintain_partitions}).
 */
@Component
public class PlatformMaintenance {

    private static final Logger log = LoggerFactory.getLogger(PlatformMaintenance.class);
    private static final int PURGE_BATCH = 10_000;
    private static final int MAX_PURGE_BATCHES = 50;

    /** What one run did; {@code errors} lists the steps that failed. */
    public record Report(List<PartitionResult> bus, int usagePartitionsCreated, int jobsPurged, List<String> errors) {
    }

    private final MaintenanceStore store;
    private final int daysAhead;
    private final int outboxKeepDays;
    private final int inboxKeepDays;
    private final int usageMonthsAhead;
    private final int jobKeepDays;

    public PlatformMaintenance(MaintenanceStore store,
            @Value("${yhrm.saas.maintenance.days-ahead:7}") int daysAhead,
            @Value("${yhrm.saas.maintenance.outbox-keep-days:7}") int outboxKeepDays,
            @Value("${yhrm.saas.maintenance.inbox-keep-days:90}") int inboxKeepDays,
            @Value("${yhrm.saas.maintenance.usage-months-ahead:3}") int usageMonthsAhead,
            @Value("${yhrm.saas.maintenance.job-keep-days:30}") int jobKeepDays) {
        this.store = store;
        this.daysAhead = daysAhead;
        this.outboxKeepDays = outboxKeepDays;
        this.inboxKeepDays = inboxKeepDays;
        this.usageMonthsAhead = usageMonthsAhead;
        this.jobKeepDays = jobKeepDays;
    }

    public Report run() {
        List<String> errors = new java.util.ArrayList<>();
        List<PartitionResult> bus = List.of();
        int usage = 0;
        int purged = 0;
        try {
            bus = store.busPartitions(daysAhead, outboxKeepDays, inboxKeepDays);
        } catch (RuntimeException e) {
            errors.add("bus-partitions: " + e.getMessage());
            log.error("Outbox/inbox partition maintenance failed", e);
        }
        try {
            usage = store.usagePartitions(usageMonthsAhead);
        } catch (RuntimeException e) {
            errors.add("usage-partitions: " + e.getMessage());
            log.error("usage_record partition maintenance failed", e);
        }
        try {
            for (int i = 0; i < MAX_PURGE_BATCHES; i++) {
                int n = store.purgeFinishedJobs(jobKeepDays, PURGE_BATCH);
                purged += n;
                if (n < PURGE_BATCH) {
                    break;
                }
            }
        } catch (RuntimeException e) {
            errors.add("job-purge: " + e.getMessage());
            log.error("Finished job purge failed", e);
        }
        Report report = new Report(bus, usage, purged, List.copyOf(errors));
        int created = bus.stream().mapToInt(PartitionResult::created).sum() + usage;
        int dropped = bus.stream().mapToInt(PartitionResult::dropped).sum();
        int kept = bus.stream().mapToInt(PartitionResult::kept).sum();
        log.info("Platform maintenance: {} partitions created, {} dropped, {} expired kept, {} finished jobs purged{}",
                created, dropped, kept, purged, errors.isEmpty() ? "" : ", failed steps " + errors.size());
        if (kept > 0) {
            log.warn("{} expired outbox/inbox partitions kept: unpublished events or unfinished deliveries (see DEAD "
                    + "jobs in the back-office)", kept);
        }
        return report;
    }
}
